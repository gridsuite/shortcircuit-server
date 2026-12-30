/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.shortcircuit.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.iidm.network.*;
import com.powsybl.network.store.client.NetworkStoreService;
import com.powsybl.network.store.client.PreloadingStrategy;
import com.powsybl.shortcircuit.*;
import org.gridsuite.computation.s3.ComputationS3Service;
import org.gridsuite.computation.service.*;
import org.gridsuite.computation.shortcircuit.ShortCircuitPostprocessor;
import org.gridsuite.computation.shortcircuit.ShortCircuitPreprocessor;
import org.gridsuite.shortcircuit.server.PropertyServerNameProvider;
import org.gridsuite.shortcircuit.server.dto.ShortCircuitAnalysisStatus;
import org.gridsuite.shortcircuit.server.dto.ShortCircuitParametersValues;
import org.gridsuite.shortcircuit.server.error.ShortCircuitException;
import org.gridsuite.shortcircuit.server.report.ReportMapperService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.gridsuite.shortcircuit.server.error.ShortcircuitBusinessErrorCode.*;
import static org.gridsuite.shortcircuit.server.service.ShortCircuitResultContext.HEADER_BUS_ID;
import static org.gridsuite.shortcircuit.server.service.ShortCircuitService.NODE_CLUSTER;

/**
 * @author Etienne Homer <etienne.homer at rte-france.com>
 */
@Service
public class ShortCircuitWorkerService extends AbstractWorkerService<ShortCircuitAnalysisResult, ShortCircuitRunContext, ShortCircuitParametersValues, ShortCircuitAnalysisResultService> {
    public static final String COMPUTATION_TYPE = "Short circuit analysis";
    private final ReportMapperService reportMapper;

    public ShortCircuitWorkerService(NetworkStoreService networkStoreService,
                                     ReportService reportService,
                                     ExecutionService executionService,
                                     NotificationService notificationService,
                                     ShortCircuitAnalysisResultService resultService,
                                     @Autowired(required = false)
                                     ComputationS3Service computationS3Service,
                                     ObjectMapper objectMapper,
                                     ReportMapperService reportMapper,
                                     ShortCircuitObserver shortCircuitObserver,
                                     PropertyServerNameProvider propertyServerNameProvider) {
        super(networkStoreService, notificationService, reportService, resultService, computationS3Service, executionService, shortCircuitObserver, objectMapper, propertyServerNameProvider);
        this.reportMapper = reportMapper;
    }

    @Override
    protected PreloadingStrategy getNetworkPreloadingStrategy() {
        return PreloadingStrategy.ALL_COLLECTIONS_NEEDED_FOR_BUS_VIEW;
    }

    @Override
    protected ShortCircuitResultContext fromMessage(Message<String> message) {
        return ShortCircuitResultContext.fromMessage(message, objectMapper);
    }

    @Override
    protected void saveResult(Network network, AbstractResultContext<ShortCircuitRunContext> resultContext, ShortCircuitAnalysisResult result) {
        var runContext = resultContext.getRunContext();
        var enrichedResult = ShortCircuitPostprocessor.process(result, runContext.getBusId(), runContext.getShortCircuitLimits());
        resultService.insertEnriched(resultContext.getResultUuid(), enrichedResult, ShortCircuitAnalysisStatus.COMPLETED.name());
    }

    @Override
    public void preRun(ShortCircuitRunContext resultContext) {
        List<String> inconsistentVoltageLevels = ShortCircuitPreprocessor.findInconsistentVoltageLevels(resultContext.getNetwork());
        if (!inconsistentVoltageLevels.isEmpty()) {
            resultContext.setVoltageLevelsWithWrongIsc(inconsistentVoltageLevels);
            throw new ShortCircuitException(INCONSISTENT_VOLTAGE_LEVELS, "Some voltage levels have wrong isc values. Check out the logs to find which ones");
        }
        super.preRun(resultContext);
    }

    @Override
    protected void sendResultMessage(AbstractResultContext<ShortCircuitRunContext> resultContext, ShortCircuitAnalysisResult result) {
        Map<String, Object> additionalData = new HashMap<>();
        additionalData.put(HEADER_BUS_ID, resultContext.getRunContext().getBusId());

        if (resultContext.getRunContext().getBusId() == null
                && (resultContext.getRunContext().isMissingShortCircuitData() || ShortCircuitPostprocessor.hasNoShortCircuitData(result))) {
            throw new ShortCircuitException(MISSING_EXTENSION_DATA, "Missing short-circuit extension data");
        }

        notificationService.sendResultMessage(resultContext.getResultUuid(), resultContext.getRunContext().getReceiver(),
                resultContext.getRunContext().getUserId(), additionalData);
    }

    @Override
    protected Map<String, Object> getDebugHeaders(AbstractResultContext<ShortCircuitRunContext> resultContext, String messageError) {
        Map<String, Object> debugHeaders = super.getDebugHeaders(resultContext, messageError);

        // --- attach bus id to distinct between a ONE_BUS and ALL_BUSES computation type
        debugHeaders.put(HEADER_BUS_ID, resultContext.getRunContext().getBusId());
        return debugHeaders;
    }

    @Override
    protected CompletableFuture<ShortCircuitAnalysisResult> getCompletableFuture(ShortCircuitRunContext runContext, String provider, UUID resultUuid) {
        List<Fault> faults = runContext.getBusId() == null ? getAllBusFaults(runContext) : getBusFaultFromBusId(runContext);
        ShortCircuitParametersValues values = runContext.getParameters();
        ShortCircuitParameters parameters = values == null || values.getCommonParameters() == null
                ? ShortCircuitParameters.load() : values.getCommonParameters();
        if (values != null) {
            ShortCircuitPreprocessor.prepareSpecificParameters(parameters, values.getSpecificParameters(), provider);
        }
        runContext.setShortCircuitLimits(ShortCircuitPostprocessor.getShortCircuitLimits(runContext.getNetwork(), faults));
        if (runContext.getDebugDir() != null) {
            parameters.setDebugDir(runContext.getDebugDir().toString());
        }
        return ShortCircuitAnalysis.runAsync(runContext.getNetwork(), faults, parameters,
                executionService.getComputationManager(), List.of(), runContext.getReportNode());
    }

    private List<String> deserializeNodeClusters(ShortCircuitRunContext context) {
        return ShortCircuitPreprocessor.parseNodeClusters(context.getParameters().getSpecificParameters());
    }

    private List<Fault> getAllBusFaults(ShortCircuitRunContext context) {
        return ShortCircuitPreprocessor.createAllBusFaults(context.getNetwork(), context.getParameters().getSpecificParameters());
    }

    private List<Fault> getBusFaultFromBusId(ShortCircuitRunContext context) {
        String busId = context.getBusId();
        Identifiable<?> identifiable = context.getNetwork().getIdentifiable(busId);

        if (identifiable instanceof BusbarSection busbarSection) {
            Bus bus = busbarSection.getTerminal().getBusView().getBus();
            throwIfBusIsOutsideNodeCluster(context, bus);
            if (bus == null) {
                throw new ShortCircuitException(BUS_OUT_OF_VOLTAGE, "Selected bus is out of voltage");
            }
            return List.of(new BusFault(bus.getId(), bus.getId()));
        }

        if (identifiable instanceof Bus bus) {
            throwIfBusIsOutsideNodeCluster(context, bus);
            String busIdFromBusView = bus.getVoltageLevel().getBusView().getMergedBus(busId).getId();
            return List.of(new BusFault(busIdFromBusView, busIdFromBusView));
        }
        throw new NoSuchElementException("No bus found for bus id " + busId);
    }

    private void throwIfBusIsOutsideNodeCluster(ShortCircuitRunContext context, Bus bus) {
        if (context.getParameters().getSpecificParameters().containsKey(NODE_CLUSTER)) {
            List<String> nodeClusters = deserializeNodeClusters(context);
            if (!nodeClusters.isEmpty() && !nodeClusters.contains(bus.getId())) {
                throw new ShortCircuitException(BUS_OUT_OF_NODE_CLUSTER, "Selected bus is outside node cluster");
            }
        }
    }

    protected String getComputationType() {
        return COMPUTATION_TYPE;
    }

    @Bean
    public Consumer<Message<String>> consumeRun1() {
        return super.consumeRun();
    }

    @Bean
    public Consumer<Message<String>> consumeRun2() {
        return super.consumeRun();
    }

    @Bean
    @Override
    public Consumer<Message<String>> consumeCancel() {
        return super.consumeCancel();
    }

    @Override
    public void postRun(ShortCircuitRunContext runContext, AtomicReference<ReportNode> rootReportNode, ShortCircuitAnalysisResult ignoredResult) {
        if (runContext.getBusId() == null && ShortCircuitPostprocessor.hasNoShortCircuitData(ignoredResult)) {
            runContext.setMissingShortCircuitData(true);
        }
        if (runContext.getReportInfos().reportUuid() != null) {
            final ReportNode report = this.reportMapper.map(rootReportNode.get(), runContext);
            observer.observe("report.send", runContext, () -> reportService.sendReport(runContext.getReportInfos().reportUuid(), report));
        }
    }

    @Override
    protected void handleNonCancellationException(AbstractResultContext<ShortCircuitRunContext> resultContext, Exception exception, AtomicReference<ReportNode> rootReporter) {
        if (exception instanceof ShortCircuitException shortCircuitException && shortCircuitException.getBusinessErrorCode() == INCONSISTENT_VOLTAGE_LEVELS) {
            postRun(resultContext.getRunContext(), rootReporter, null);
            sendResultMessage(resultContext, null);
        }
        resultService.insertStatus(Collections.singletonList(resultContext.getResultUuid()), ShortCircuitAnalysisStatus.FAILED);
    }

    @Override
    protected void setRunningStatus(UUID resultUuid) {
        resultService.insertStatus(List.of(resultUuid), ShortCircuitAnalysisStatus.RUNNING);
    }

    @Override
    protected boolean canBeCancelled(UUID resultUuid) {
        return resultService.findStatus(resultUuid) == ShortCircuitAnalysisStatus.RUNNING;
    }
}
