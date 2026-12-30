/**
 * Copyright (c) 2023, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.shortcircuit.server.service;

import com.powsybl.contingency.violations.LimitViolation;
import com.powsybl.contingency.violations.LimitViolationType;
import com.powsybl.shortcircuit.*;
import com.vladmihalcea.sql.SQLStatementCountValidator;
import org.gridsuite.computation.dto.shortcircuit.EnrichedShortCircuitResult;
import org.gridsuite.shortcircuit.server.entities.FaultResultEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.gridsuite.shortcircuit.server.TestUtils.MOCK_RUN_CONTEXT;
import static org.gridsuite.shortcircuit.server.TestUtils.assertRequestsCount;

/**
 * @author Etienne HOMER <etienne.homer at rte-france.com>
 */
@SpringBootTest
class ShortCircuitResultServiceTest {
    private static final FeederResult FEEDER_RESULT_1 = new MagnitudeFeederResult("CONN_ID_1", 22.17);
    private static final FeederResult FEEDER_RESULT_2 = new MagnitudeFeederResult("CONN_ID_2", 18.57);
    private static final LimitViolation LIMIT_VIOLATION_1 = new LimitViolation("SUBJECT_1", LimitViolationType.HIGH_SHORT_CIRCUIT_CURRENT, 25.63, 4f, 33.54);
    private static final LimitViolation LIMIT_VIOLATION_2 = new LimitViolation("SUBJECT_2", LimitViolationType.LOW_SHORT_CIRCUIT_CURRENT, 12.17, 2f, 10.56);

    private static final UUID RESULT_UUID = UUID.fromString("0c8de370-3e6c-4d72-b292-d355a97e0d5d");

    @Autowired
    private ShortCircuitAnalysisResultService shortCircuitAnalysisResultRepository;

    @Autowired
    private SupervisionService supervisionService;

    @BeforeEach
    void setUp() {
        supervisionService.deleteAllResults();
        SQLStatementCountValidator.reset();
    }

    @Test
    void insertEnrichedResultPersistsPerBusLimits() {
        FaultResult fault = new MagnitudeFaultResult(new BusFault("bus1", "ELEMENT_ID"), 80.0,
                List.of(), List.of(), 50.0, FaultResult.Status.SUCCESS);
        EnrichedShortCircuitResult enriched = new EnrichedShortCircuitResult(new ShortCircuitAnalysisResult(List.of(fault)), null,
                java.util.Map.of("bus1", new EnrichedShortCircuitResult.ShortCircuitLimit("VL1", 10.0, 100.0)));

        shortCircuitAnalysisResultRepository.insertEnriched(RESULT_UUID, enriched, "OK");

        FaultResultEntity storedFault = shortCircuitAnalysisResultRepository.findFullResults(RESULT_UUID).orElseThrow()
                .getFaultResults().iterator().next();
        assertThat(storedFault.getFault().getVoltageLevelId()).isEqualTo("VL1");
        assertThat(storedFault.getIpMin()).isEqualTo(10.0);
        assertThat(storedFault.getIpMax()).isEqualTo(100.0);
        assertThat(storedFault.getDeltaCurrentIpMin()).isEqualTo(40.0);
        assertThat(storedFault.getDeltaCurrentIpMax()).isEqualTo(-50.0);
    }

    @Test
    void insertEnrichedResultDoesNotPersistEmptyAllBusFaultList() {
        var enriched = new EnrichedShortCircuitResult(new ShortCircuitAnalysisResult(List.of()), null, Map.of());

        shortCircuitAnalysisResultRepository.insertEnriched(RESULT_UUID, enriched, "COMPLETED");

        assertThat(shortCircuitAnalysisResultRepository.findFullResults(RESULT_UUID)).isEmpty();
        assertThat(shortCircuitAnalysisResultRepository.findStatus(RESULT_UUID).name()).isEqualTo("COMPLETED");
    }

    @Test
    void insertEnrichedResultPersistsEmptySingleBusFaultList() {
        var enriched = new EnrichedShortCircuitResult(new ShortCircuitAnalysisResult(List.of()), "bus1", Map.of());

        shortCircuitAnalysisResultRepository.insertEnriched(RESULT_UUID, enriched, "COMPLETED");

        assertThat(shortCircuitAnalysisResultRepository.findFullResults(RESULT_UUID)).isPresent();
        assertThat(shortCircuitAnalysisResultRepository.findFullResults(RESULT_UUID).orElseThrow().getFaultResults()).isEmpty();
    }

    @Test
    void deleteResultTest() {
        final FaultResult fault1 = new MagnitudeFaultResult(new BusFault("VLHV1_0", "ELEMENT_ID_1"), 17.0,
                List.of(), List.of(LIMIT_VIOLATION_1, LIMIT_VIOLATION_2),
                45.3, FaultResult.Status.SUCCESS);
        final FaultResult fault2 = new MagnitudeFaultResult(new BusFault("VLHV2_0", "ELEMENT_ID_2"), 18.0,
                List.of(FEEDER_RESULT_1), List.of(LIMIT_VIOLATION_1),
                47.3, FaultResult.Status.SUCCESS);
        final FaultResult fault3 = new MagnitudeFaultResult(new BusFault("VLGEN_0", "ELEMENT_ID_3"), 19.0,
                List.of(FEEDER_RESULT_1, FEEDER_RESULT_2), List.of(),
                49.3, FaultResult.Status.SUCCESS);

        ShortCircuitAnalysisResult results = new ShortCircuitAnalysisResult(List.of(fault1, fault2, fault3));
        shortCircuitAnalysisResultRepository.insert(RESULT_UUID, results, MOCK_RUN_CONTEXT.getBusId(), Map.of(), "OK");
        SQLStatementCountValidator.reset();

        shortCircuitAnalysisResultRepository.delete(RESULT_UUID);

        // 5 deletes for one result :
        // - its global status,
        // - all its limitVioltions
        // - all its feeders
        // - all its faultResults
        // - the result itself
        assertRequestsCount(4, 0, 0, 5);
    }
}
