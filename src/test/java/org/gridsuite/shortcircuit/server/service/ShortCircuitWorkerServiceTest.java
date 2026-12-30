/**
 * Copyright (c) 2023, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.shortcircuit.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.computation.ComputationManager;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.Terminal.BusView;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.network.store.client.NetworkStoreService;
import com.powsybl.network.store.client.PreloadingStrategy;
import com.powsybl.shortcircuit.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.assertj.core.api.WithAssertions;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.error.ComputationRunException;
import org.gridsuite.computation.s3.ComputationS3Service;
import org.gridsuite.computation.service.ExecutionService;
import org.gridsuite.computation.service.NotificationService;
import org.gridsuite.computation.service.ReportService;
import org.gridsuite.shortcircuit.server.PropertyServerNameProvider;
import org.gridsuite.shortcircuit.server.TestUtils;
import org.gridsuite.shortcircuit.server.dto.ShortCircuitParametersValues;
import org.gridsuite.shortcircuit.server.report.ReportMapperService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.services.s3.S3Client;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import static org.gridsuite.shortcircuit.server.service.ShortCircuitService.NODE_CLUSTER;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith({ MockitoExtension.class })
@Slf4j
class ShortCircuitWorkerServiceTest implements WithAssertions {
    @Mock NetworkStoreService networkStoreService;
    @Mock ReportService reportService;
    @Mock ExecutionService executionService;
    @Mock NotificationService notificationService;
    @Mock ShortCircuitAnalysisResultService resultService;
    @Mock ComputationS3Service computationS3Service;
    @Mock ObjectMapper objectMapper;
    @Mock ReportMapperService reportMapperService;
    @Mock Network network;
    @Mock VariantManager variantManager;
    @MockitoSpyBean
    private S3Client s3Client;

    private ShortCircuitWorkerService workerService;

    @BeforeEach
    void init() {
        workerService = new ShortCircuitWorkerService(
                networkStoreService,
                reportService,
                executionService,
                notificationService,
                resultService,
                computationS3Service,
                objectMapper,
                reportMapperService,
                new ShortCircuitObserver(ObservationRegistry.create(), new SimpleMeterRegistry()),
                new PropertyServerNameProvider("server-name")
        );
    }

    @Test
    void testLogsMappersIsCalled() throws Exception {
        final ShortCircuitAnalysisResult analysisResult = new ShortCircuitAnalysisResult(List.of());
        final Message<String> message = new GenericMessage<>("test");
        final UUID networkUuid = UUID.fromString("11111111-1111-1111-1111-111111111111");
        final UUID reportUuid = UUID.fromString("22222222-2222-2222-2222-222222222222");
        final UUID resultUuid = UUID.fromString("33333333-3333-3333-3333-333333333333");
        final String reporterId = "44444444-4444-4444-4444-444444444444";
        final ShortCircuitRunContext runContext = ShortCircuitRunContext.builder()
            .networkUuid(networkUuid)
            .parameters(ShortCircuitParametersValues.builder().build())
            .provider("configured-provider")
            .reportInfos(new ReportInfos(reportUuid, reporterId, "AllBusesShortCircuitAnalysis"))
            .debug(false)
            .build();
        final ShortCircuitResultContext resultContext = new ShortCircuitResultContext(resultUuid, runContext);
        final Network.BusView busViewMocked = Mockito.mock(Network.BusView.class);
        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles("i18n.reports")
                .withMessageTemplate("test").build();

        try (MockedStatic<ShortCircuitAnalysis> shortCircuitAnalysisMockedStatic = mockStatic(ShortCircuitAnalysis.class);
             MockedStatic<ShortCircuitResultContext> shortCircuitResultContextMockedStatic = mockStatic(ShortCircuitResultContext.class)) {
            shortCircuitAnalysisMockedStatic.when(() -> ShortCircuitAnalysis.runAsync(
                    any(Network.class), anyList(), any(ShortCircuitParameters.class), any(ComputationManager.class), anyList(), any(ReportNode.class)))
                    .thenReturn(CompletableFuture.completedFuture(analysisResult));
            shortCircuitResultContextMockedStatic.when(() -> ShortCircuitResultContext.fromMessage(message, objectMapper)).thenReturn(resultContext);
            when(networkStoreService.getNetwork(eq(networkUuid), any(PreloadingStrategy.class))).thenReturn(network);
            when(executionService.getComputationManager()).thenReturn(mock(ComputationManager.class));
            when(network.getVariantManager()).thenReturn(variantManager);
            when(network.getBusView()).thenReturn(busViewMocked);
            when(busViewMocked.getBusStream()).thenAnswer(invocation -> Stream.empty());
            when(reportMapperService.map(any(ReportNode.class), any(ShortCircuitRunContext.class))).thenReturn(reportNode);
            workerService.consumeRun().accept(message);
            shortCircuitAnalysisMockedStatic.verify(() -> ShortCircuitAnalysis.runAsync(
                    eq(network), anyList(), any(ShortCircuitParameters.class), any(ComputationManager.class), anyList(), any(ReportNode.class)));
            verify(reportMapperService, times(1)).map(any(ReportNode.class), any(ShortCircuitRunContext.class));
            verify(reportService, times(1)).sendReport(reportUuid, reportNode);
        }
    }

    @Test
    void testGetBusFaultFromOutOfVoltageBus() throws Exception {
        var analysisProvider = spy(new ShortCircuitAnalysisProviderMock(new ShortCircuitAnalysisResult(Collections.emptyList())));
        var message = new GenericMessage<>("test");
        var runContext = mock(ShortCircuitRunContext.class);
        var resultContext = new ShortCircuitResultContext(UUID.randomUUID(), runContext);
        var busbarSection = mock(BusbarSection.class);
        var terminal = mock(Terminal.class);
        var busView = mock(BusView.class);
        var busId = "bus1";

        when(runContext.getBusId()).thenReturn(busId);
        when(runContext.getNetwork()).thenReturn(network);
        when(networkStoreService.getNetwork(any(), any())).thenReturn(network);
        doReturn(busbarSection).when(network).getIdentifiable(busId);
        when(network.getVariantManager()).thenReturn(variantManager);
        when(busbarSection.getTerminal()).thenReturn(terminal);
        when(terminal.getBusView()).thenReturn(busView);
        when(busView.getBus()).thenReturn(null);
        when(runContext.getParameters())
                .thenReturn(ShortCircuitParametersValues.builder().specificParameters(Map.of(NODE_CLUSTER, "bus1, bus2"))
                        .build());

        try (var shortCircuitAnalysisMockedStatic = TestUtils.injectShortCircuitAnalysisProvider(analysisProvider);
             var shortCircuitResultContextMockedStatic = mockStatic(ShortCircuitResultContext.class)) {
            shortCircuitResultContextMockedStatic.when(() -> ShortCircuitResultContext.fromMessage(message, objectMapper)).thenReturn(resultContext);
            final var run = workerService.consumeRun();
            assertThrows(ComputationRunException.class, () -> run.accept(message));
        }
    }

    @Test
    void testGetFaultsBusesFromNodeCluster() throws Exception {
        var analysisProvider = spy(new ShortCircuitAnalysisProviderMock(new ShortCircuitAnalysisResult(Collections.emptyList())));
        var message = new GenericMessage<>("test");
        final UUID networkUuid = UUID.fromString("11111111-1111-1111-1111-111111111111");
        Network eurostagNetwork = EurostagTutorialExample1Factory.create();
        final ShortCircuitRunContext runContext = ShortCircuitRunContext.builder()
                .networkUuid(networkUuid)
                .parameters(ShortCircuitParametersValues.builder().specificParameters(Map.of(NODE_CLUSTER, "VLGEN_0, VLHV1_0")).build())
                .debug(false)
                .build();
        var resultContext = new ShortCircuitResultContext(UUID.randomUUID(), runContext);
        when(networkStoreService.getNetwork(any(), any())).thenReturn(eurostagNetwork);

        try (var ignored = TestUtils.injectShortCircuitAnalysisProvider(analysisProvider);
             var shortCircuitResultContextMockedStatic = mockStatic(ShortCircuitResultContext.class)) {
            shortCircuitResultContextMockedStatic.when(() -> ShortCircuitResultContext.fromMessage(message, objectMapper)).thenReturn(resultContext);
            final var run = workerService.consumeRun();
            String errorMessage = assertThrows(ComputationRunException.class, () -> run.accept(message)).getMessage();
            assertThat(errorMessage).contains("Short circuit provider not found null");
        }
    }

    @Test
    void testBuseIdOutsideNodeCluster() throws Exception {
        var analysisProvider = spy(new ShortCircuitAnalysisProviderMock(new ShortCircuitAnalysisResult(Collections.emptyList())));
        var message = new GenericMessage<>("test");
        var runContext = mock(ShortCircuitRunContext.class);
        var resultContext = new ShortCircuitResultContext(UUID.randomUUID(), runContext);
        var busId = "bus3";
        var busbarSection = mock(BusbarSection.class);
        var terminal = mock(Terminal.class);
        var busView = mock(BusView.class);
        var bus = mock(Bus.class);

        when(runContext.getBusId()).thenReturn(busId);
        when(runContext.getNetwork()).thenReturn(network);
        when(networkStoreService.getNetwork(any(), any())).thenReturn(network);
        when(network.getVariantManager()).thenReturn(variantManager);
        when(runContext.getParameters())
                .thenReturn(ShortCircuitParametersValues.builder().specificParameters(Map.of(NODE_CLUSTER, "bus1, bus2"))
                        .build());
        doReturn(busbarSection).when(network).getIdentifiable(busId);
        doReturn(terminal).when(busbarSection).getTerminal();
        doReturn(busView).when(terminal).getBusView();
        doReturn(bus).when(busView).getBus();
        doReturn(busId).when(bus).getId();

        try (var shortCircuitAnalysisMockedStatic = TestUtils.injectShortCircuitAnalysisProvider(analysisProvider);
             var shortCircuitResultContextMockedStatic = mockStatic(ShortCircuitResultContext.class)) {
            shortCircuitResultContextMockedStatic.when(() -> ShortCircuitResultContext.fromMessage(message, objectMapper)).thenReturn(resultContext);
            final var run = workerService.consumeRun();
            String errorMessage = assertThrows(ComputationRunException.class, () -> run.accept(message)).getMessage();
            assertThat(errorMessage).contains("Selected bus is outside node cluster");
        }
    }

    @AllArgsConstructor
    private static final class ShortCircuitAnalysisProviderMock implements ShortCircuitAnalysisProvider {
        private final ShortCircuitAnalysisResult result;

        @Override
        public String getName() {
            return "ShortCircuitAnalysisMock";
        }

        @Override
        public String getVersion() {
            return "1.0";
        }

        @Override
        public CompletableFuture<ShortCircuitAnalysisResult> run(Network network, List<Fault> faults, ShortCircuitParameters parameters, ComputationManager computationManager, List<FaultParameters>
                faultParameters) {
            return CompletableFuture.completedFuture(this.result);
        }

        @Override
        public CompletableFuture<ShortCircuitAnalysisResult> run(Network network, List<Fault> faults, ShortCircuitParameters parameters, ComputationManager computationManager, List<FaultParameters>
                faultParameters, ReportNode reportNode) {
            return CompletableFuture.completedFuture(this.result);
        }
    }
}
