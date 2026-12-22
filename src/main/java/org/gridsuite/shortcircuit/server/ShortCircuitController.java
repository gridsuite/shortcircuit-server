/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.shortcircuit.server;

import com.powsybl.contingency.violations.LimitViolationType;
import com.powsybl.iidm.network.ThreeSides;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.AllArgsConstructor;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.dto.shortcircuit.EnrichedShortCircuitResult;
import org.gridsuite.computation.service.UuidGeneratorService;
import org.gridsuite.computation.shortcircuit.ShortCircuitPostprocessor;
import org.gridsuite.shortcircuit.server.dto.*;
import org.gridsuite.shortcircuit.server.service.ShortCircuitAnalysisResultService;
import org.gridsuite.shortcircuit.server.service.ShortCircuitRunContext;
import org.gridsuite.shortcircuit.server.service.ShortCircuitService;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static com.powsybl.shortcircuit.Fault.FaultType;
import static org.gridsuite.computation.service.NotificationService.HEADER_USER_ID;
import static org.springframework.http.MediaType.*;

/**
 * @author Etienne Homer <etienne.homer at rte-france.com>
 */
@RestController
@RequestMapping(value = "/" + ShortCircuitApi.API_VERSION)
@Tag(name = "Short circuit server")
@AllArgsConstructor
public class ShortCircuitController {
    public static final String ATTACHMENT = "attachment";

    private final ShortCircuitService shortCircuitService;
    private final UuidGeneratorService uuidGeneratorService;
    private final ShortCircuitAnalysisResultService shortCircuitAnalysisResultService;

    @PostMapping(value = "/networks/{networkUuid}/run-and-save", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Run a short circuit analysis on a network")
    @ApiResponse(responseCode = "200", description = "The short circuit analysis has been performed")
    public ResponseEntity<UUID> runAndSave(@Parameter(description = "Network UUID") @PathVariable("networkUuid") UUID networkUuid,
                                           @Parameter(description = "Variant Id") @RequestParam(name = "variantId", required = false) String variantId,
                                           @Parameter(description = "Result receiver") @RequestParam(name = "receiver", required = false) String receiver,
                                           @Parameter(description = "reportUuid") @RequestParam(name = "reportUuid", required = false) UUID reportUuid,
                                           @Parameter(description = "reporterId") @RequestParam(name = "reporterId", required = false) String reporterId,
                                           @Parameter(description = "The type name for the report") @RequestParam(name = "reportType", required = false) String reportType,
                                           @Parameter(description = "Bus Id - Used for analysis targeting one bus") @RequestParam(name = "busId", required = false) String busId,
                                           @Parameter(description = "Debug") @RequestParam(name = "debug", required = false, defaultValue = "false") boolean debug,
                                           @Parameter(description = "ID of parameters to use, fallback on default ones if none") @RequestParam(name = "parametersUuid", required = false) UUID
                                                   parametersUuid,
                                           @Parameter(description = "resultUuid") @RequestParam(name = "resultUuid", required = false) UUID resultUuid,
                                           @RequestHeader(HEADER_USER_ID) String userId) {
        UUID resultUuidToRun = resultUuid != null ? resultUuid : uuidGeneratorService.generate();
        ShortCircuitRunContext shortCircuitRunContext = ShortCircuitRunContext.builder()
                .resultUuid(resultUuidToRun)
                .networkUuid(networkUuid)
                .variantId(variantId)
                .receiver(receiver)
                .reportInfos(ReportInfos.builder().reportUuid(reportUuid).reporterId(reporterId).computationType(reportType).build())
                .userId(userId)
                .parametersUuid(parametersUuid)
                .busId(busId)
                .debug(debug)
                .build();
        return ResponseEntity.ok().contentType(APPLICATION_JSON).body(shortCircuitService.runAndSaveResult(shortCircuitRunContext));
    }

    @GetMapping(value = "/results/{resultUuid}", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get a short circuit analysis result from the database")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The short circuit analysis result"),
        @ApiResponse(responseCode = "404", description = "Short circuit analysis result has not been found")})
    public ResponseEntity<ShortCircuitAnalysisResult> getResult(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                                                @Parameter(description = "BASIC (faults without limits and feeders), " +
                                                                    "FULL (faults with both), " +
                                                                    "WITH_LIMIT_VIOLATIONS (like FULL but only those with limit violations) or " +
                                                                    "NONE (no fault)") @RequestParam(name = "mode", required = false, defaultValue = "WITH_LIMIT_VIOLATIONS") FaultResultsMode mode) {
        ShortCircuitAnalysisResult result = shortCircuitService.getResult(resultUuid, mode);
        return result != null ? ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(result)
                : ResponseEntity.notFound().build();
    }

    @GetMapping(value = "/results/{resultUuid}/fault_results/icc", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get a map from fault results for a given short circuit analysis result and a specific voltage level")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The map busId -> ICC is returned")})
    public ResponseEntity<Map<String, Double>> getResult(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                                        @Parameter(description = "Voltage level ID to filter on") @RequestParam(value = "voltageLevelId")String voltageLevelId) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(shortCircuitService.getBasicResultForSpecificEquipment(resultUuid, voltageLevelId));
    }

    @PostMapping(value = "/results/{resultUuid}/csv", produces = APPLICATION_OCTET_STREAM_VALUE)
    @Operation(summary = "Get a short circuit analysis csv result from the database")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The short circuit analysis csv export"),
        @ApiResponse(responseCode = "404", description = "Short circuit analysis result has not been found")})
    public ResponseEntity<byte[]> getZippedCsvExportFaultResult(
            @Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
            @Parameter(description = "network UUID") @RequestParam(value = "networkUuid", required = false) UUID networkUuid,
            @Parameter(description = "variant Id") @RequestParam(name = "variantId", required = false) String variantId,
            @Parameter(description = "Filters") @RequestParam(name = "filters", required = false) String filters,
            @Parameter(description = "Global Filters") @RequestParam(name = "globalFilters", required = false) String globalFilters,
            @Parameter(description = "Sort parameters") Sort sort,
            @Parameter(description = "Csv headers and translations payload") @RequestBody CsvExportParams csvExportParams) {
        List<FaultResult> faultResults;
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.setContentType(APPLICATION_OCTET_STREAM);
        if (csvExportParams.oneBusCase()) {
            faultResults = List.of(shortCircuitService.getOneBusFaultResult(resultUuid, filters, sort));
            httpHeaders.setContentDispositionFormData(ATTACHMENT, "oneBus-results.zip");
        } else {
            Page<FaultResult> resultPage = shortCircuitService.getFaultResultsPage(networkUuid, variantId, resultUuid, FaultResultsMode.FULL, filters, globalFilters, Pageable.unpaged(sort));
            faultResults = resultPage.getContent();
            httpHeaders.setContentDispositionFormData(ATTACHMENT, "allBuses-results.zip");
        }
        return ResponseEntity.ok()
                .headers(httpHeaders)
                .contentType(MediaType.parseMediaType(APPLICATION_OCTET_STREAM_VALUE))
                .body(shortCircuitService.getZippedCsvExportResult(faultResults, csvExportParams));
    }

    @GetMapping(value = "/results/{resultUuid}/fault_results/paged", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get a fault results page for a given short circuit analysis result")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The page of fault results"),
        @ApiResponse(responseCode = "404", description = "Short circuit analysis result has not been found")})
    public ResponseEntity<Page<FaultResult>> getPagedFaultResults(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                                                  @Parameter(description = "network UUID") @RequestParam(value = "networkUuid", required = false) UUID networkUuid,
                                                                  @Parameter(description = "variant Id") @RequestParam(name = "variantId", required = false) String variantId,
                                                                  @Parameter(description = "Filters") @RequestParam(name = "filters", required = false) String filters,
                                                                  @Parameter(description = "Global Filters") @RequestParam(name = "globalFilters", required = false) String globalFilters,
                                                                  @Parameter(description = "BASIC (faults without limits and feeders), " +
                                                                          "FULL (faults with both), " +
                                                                          "WITH_LIMIT_VIOLATIONS (like FULL but only those with limit violations) or " +
                                                                          "NONE (no fault)") @RequestParam(name = "mode", required = false, defaultValue = "FULL") FaultResultsMode mode,
                                                                  Pageable pageable) {
        Page<FaultResult> faultResultsPage = shortCircuitService.getFaultResultsPage(networkUuid, variantId, resultUuid, mode, filters, globalFilters, pageable);
        if (faultResultsPage.isEmpty()) {
            return ResponseEntity.noContent().build();
        } else {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(faultResultsPage);
        }
    }

    @GetMapping(value = "/results/{resultUuid}/feeder_results/paged", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get a feeder results page for a given short circuit analysis result")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The page of feeder results"),
        @ApiResponse(responseCode = "404", description = "Short circuit analysis result has not been found")})
    public ResponseEntity<Page<FeederResult>> getPagedFeederResults(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                                                    @Parameter(description = "Filters") @RequestParam(name = "filters", required = false) String stringFilters,
                                                                    Pageable pageable) {
        Page<FeederResult> feederResultsPage = shortCircuitService.getFeederResultsPage(resultUuid, stringFilters, pageable);
        if (feederResultsPage == null) {
            return ResponseEntity.notFound().build();
        } else if (feederResultsPage.isEmpty()) {
            return ResponseEntity.noContent().build();
        } else {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(feederResultsPage);
        }
    }

    @DeleteMapping(value = "/results", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Delete the given short circuit analysis results from the database")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The given short circuit analysis results have been deleted")})
    public ResponseEntity<Void> deleteResults(@Parameter(description = "Results UUID") @RequestParam(value = "resultsUuids") List<UUID> resultsUuids) {
        shortCircuitService.deleteResults(resultsUuids);
        return ResponseEntity.ok().build();
    }

    @GetMapping(value = "/results/{resultUuid}/status", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get the short circuit analysis status from the database")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The short circuit analysis status")})
    public ResponseEntity<String> getStatus(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid) {
        ShortCircuitAnalysisStatus result = shortCircuitService.getStatus(resultUuid);
        return ResponseEntity.ok().body(result != null ? result.name() : null);
    }

    @PutMapping(value = "/results/invalidate-status", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Invalidate the short circuit analysis status from the database")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The short circuit analysis status has been invalidated")})
    public ResponseEntity<Void> invalidateStatus(@Parameter(description = "Result uuids") @RequestParam(name = "resultUuid") List<UUID> resultUuids) {
        shortCircuitService.setStatus(resultUuids, ShortCircuitAnalysisStatus.NOT_DONE);
        return ResponseEntity.ok().build();
    }

    @PutMapping(value = "/results/{resultUuid}/stop", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Stop a short circuit analysis computation")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The short circuit analysis has been stopped")})
    public ResponseEntity<Void> stop(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                     @Parameter(description = "Result receiver") @RequestParam(name = "receiver") String receiver,
                                     @RequestHeader(HEADER_USER_ID) String userId) {
        shortCircuitService.stop(resultUuid, receiver, userId);
        return ResponseEntity.ok().build();
    }

    @GetMapping(value = "/results/{resultUuid}/branch-sides", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get list of branch sides")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The list of fault types")})
    public ResponseEntity<List<ThreeSides>> getBranchSides(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(shortCircuitService.getBranchSides(resultUuid));
    }

    @GetMapping(value = "/results/{resultUuid}/fault-types", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get list of fault types")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The list of fault types")})
    public ResponseEntity<List<FaultType>> getFaultTypes(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(shortCircuitService.getFaultTypes(resultUuid));
    }

    @GetMapping(value = "/results/{resultUuid}/limit-violation-types", produces = APPLICATION_JSON_VALUE)
    @Operation(summary = "Get list of limit violation types")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "The list of limit violation types"))
    public ResponseEntity<List<LimitViolationType>> getLimitTypes(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(shortCircuitService.getLimitTypes(resultUuid));
    }

    @GetMapping(value = "/results/{resultUuid}/download-debug-file", produces = "application/json")
    @Operation(summary = "Download a short circuit analysis debug file")
    @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "Short circuit analysis debug file"),
        @ApiResponse(responseCode = "404", description = "Short circuit analysis debug file has not been found")})
    public ResponseEntity<Resource> downloadDebugFile(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid) {
        return shortCircuitService.downloadDebugFile(resultUuid);
    }

    @PostMapping(value = "/results/{resultUuid}", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @Operation(summary = "Save short circuit results")
    @ApiResponses(value = {@ApiResponse(responseCode = "201", description = "The short circuit results have been saved to database")})
    public ResponseEntity<Void> saveResult(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                           @RequestBody com.powsybl.shortcircuit.ShortCircuitAnalysisResult result) {
        shortCircuitAnalysisResultService.insert(
            resultUuid,
            result,
            null,
            Map.of(),
            ShortCircuitAnalysisStatus.COMPLETED.name()
        );
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping(value = "/results/{resultUuid}/enriched", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @Operation(summary = "Save enriched short circuit results")
    @ApiResponses(value = {@ApiResponse(responseCode = "201", description = "The enriched short circuit results have been saved")})
    public ResponseEntity<Void> saveEnrichedResult(@Parameter(description = "Result UUID") @PathVariable("resultUuid") UUID resultUuid,
                                                   @RequestBody EnrichedShortCircuitResult result) {
        String status = result.busId() == null && ShortCircuitPostprocessor.hasNoShortCircuitData(result.result())
                ? ShortCircuitAnalysisStatus.FAILED.name() : ShortCircuitAnalysisStatus.COMPLETED.name();
        shortCircuitAnalysisResultService.insertEnriched(resultUuid, result, status);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
