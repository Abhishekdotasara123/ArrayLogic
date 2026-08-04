package com.sim.spriced.application.services;

import com.sim.spriced.platform.BusinessInterface.ApplicationInterface;
import com.sim.spriced.platform.BusinessInterface.PlatformContext;
import com.sim.spriced.platform.BusinessInterface.TransactionData;
import com.sim.spriced.platform.commons_management_layer.Models.ReadFilter;
import com.sim.spriced.platform.commons_management_layer.Enums.ValidationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Platform adapter. Compact-row transformation is kept in CompactHistoryProcessor. */
@Service("pricing-history/1.0")
public class PricingHistoryService implements ApplicationInterface {

    private static final Logger log = LoggerFactory.getLogger(PricingHistoryService.class);
    private final CompactHistoryProcessor processor;
    private final HistoryPolicyProvider policyProvider;

    public PricingHistoryService(CompactHistoryProcessor processor,
                                 HistoryPolicyProvider policyProvider) {
        this.processor = processor;
        this.policyProvider = policyProvider;
    }

    /**
     * Fetches all versions for the request's business key, selects the latest version,
     * prepares the compact history row, and returns an insert operation to the platform.
     */
    @Override
    public TransactionData execute(PlatformContext context, TransactionData data) {
        long startedAt = System.nanoTime();
        Map<String, Object> request = data.getRequestData();
        log.debug("Received pricing history request. requestColumns={}", request == null ? null : request.keySet());

        if (request == null) {
            throw new IllegalArgumentException("Request data is required");
        }
        String requestedEntity = Objects.toString(request.get("entity"), null);
        HistoryPolicyProvider.HistoryPolicy policy = requestedEntity == null ? policyProvider.policyForRequest(request) : policyProvider.policyFor(requestedEntity);
        CompactHistoryProcessor.Config config = new CompactHistoryProcessor.Config(policy.entity(), policy.primary_key(), policy.key_columns(), policy.mapping_columns(), policy.history_columns(), policy.history_date_column(), policy.id_column());
        log.info("Loaded request configuration. config={}", config);

        Object primaryKeyValue = request.get(config.primaryKey());
        if (primaryKeyValue == null) {
            log.error("Pricing history request is missing its primary key. entity={}, primaryKey={}, "
                    + "requestColumns={}", config.entity(), config.primaryKey(), request.keySet());
            throw new IllegalArgumentException("Request must contain primary key '"
                    + config.primaryKey() + "'");
        }

        log.info("Starting pricing history request. entity={}, primaryKey={}, value={}",
                config.entity(), config.primaryKey(), primaryKeyValue);
        ReadFilter primaryKeyFilter = ReadFilter.builder().attributeName(config.primaryKey()).operator("=").logicalOperator("").beginScope("").endScope("").attributeValue(primaryKeyValue).build();
        log.debug("Fetching history versions with dynamic ReadFilter. entity={}, primaryKey={}", config.entity(), config.primaryKey());

        List<Map<String, Object>> versions = context.fetchDataFromDB(config.entity(), List.of(primaryKeyFilter), List.of("*"));
        int versionCount = versions == null ? 0 : versions.size();
        log.debug("Fetched history versions. entity={}, primaryKeyValue={}, versionCount={}", config.entity(), primaryKeyValue, versionCount);

        Map<String, Object> current = versions == null || versions.isEmpty() ? new LinkedHashMap<>() : processor.latestVersion(versions, config.historyDateColumn());
        log.debug("Resolved source row for insert. entity={}, existingRow={}, sourceColumns={}", config.entity(), !current.isEmpty(), current.keySet());

        CompactHistoryProcessor.Mutation mutation = processor.prepareMutation(current, request, config, OffsetDateTime.now().toString());

        Map<String, Object> next = mutation.data();
        log.debug("Prepared response row. entity={}, responseColumns={}", config.entity(), next.keySet());

        data.setResponse(config.entity(), List.of(Map.of("operation", mutation.operation(), "data", next)));

        log.debug("Attached mutation to transaction response. entity={}, operation={}", config.entity(), mutation.operation());

        log.info("Pricing history mutation prepared. entity={}, operation={}, primaryKeyValue={}, "
                        + "existingVersions={}, elapsedMs={}", config.entity(), mutation.operation(), primaryKeyValue, versionCount, (System.nanoTime() - startedAt) / 1_000_000);
        return data;
    }

    /** Marks the transaction as valid; detailed request validation occurs during execution. */
    @Override
    public ValidationStatus validate(TransactionData message) {
        log.debug("Pricing history validation completed with status={}",
                ValidationStatus.VALIDATION_SUCCESS);
        return ValidationStatus.VALIDATION_SUCCESS;
    }

    /** Returns the transaction unchanged because this service performs transformation in execute. */
    @Override
    public TransactionData transform(TransactionData requestData) {
        log.debug("Pricing history transform invoked; returning transaction unchanged");
        return requestData;
    }
}
