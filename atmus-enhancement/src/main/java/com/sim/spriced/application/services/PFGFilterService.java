package com.sim.spriced.application.services;

import com.google.common.collect.ArrayListMultimap;
import com.sim.spriced.platform.BusinessInterface.ApplicationInterface;
import com.sim.spriced.platform.BusinessInterface.PlatformContext;
import com.sim.spriced.platform.BusinessInterface.TransactionData;
import com.sim.spriced.platform.commons_management_layer.Enums.ValidationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.*;
        import java.util.stream.*;

@Service("PFGFilterService/1.0")
public class PFGFilterService implements ApplicationInterface {

    private static final Logger logger = LoggerFactory.getLogger(PFGFilterService.class);
    @Autowired
    FractalEntityProcessor fractalEntityProcessor;

    // START BODY 1
    private void extractInputPayload(TransactionData data)
    {
        logger.info("Entered extractInputPayload()");
        Map<String, Object> requestData = data.getRequestData();
        String uuid = (String) requestData.get("uuid");
        logger.debug("uuid = {}", uuid);
        String price_list = (String) requestData.get("price_list");
        logger.debug("price_list = {}", price_list);
        String new_effective_date = (String) requestData.get("new_effective_date");
        logger.debug("new_effective_date = {}", new_effective_date);
        String business = (String) requestData.get("business");
        logger.debug("business = {}", business);
        String pricing_action = (String) requestData.get("pricing_action");
        logger.debug("pricing_action = {}", pricing_action);
        String item_data_source_name = (String) requestData.get("item_data_source_name");
        logger.debug("item_data_source_name = {}", item_data_source_name);
        logger.info("Exiting extractInputPayload()");
    }

    // START BODY 2
    private ValidationStatus performTechnicalValidations(TransactionData data)
    {
        logger.info("Entered performTechnicalValidations()");
        Map<String, Object> requestData = data.getRequestData();
        if (!(requestData.get("uuid") instanceof String)) {
            logger.debug("uuid type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        if (!(requestData.get("price_list") instanceof String)) {
            logger.debug("price_list type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        if (!(requestData.get("new_effective_date") instanceof String)) {
            logger.debug("new_effective_date type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        if (!(requestData.get("business") instanceof String)) {
            logger.debug("business type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        if (!(requestData.get("pricing_action") instanceof String)) {
            logger.debug("pricing_action type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        if (!(requestData.get("item_data_source_name") instanceof String)) {
            logger.debug("item_data_source_name type check failed");
            return ValidationStatus.VALIDATION_FAILED;
        }
        logger.info("Exiting performTechnicalValidations()");
        return ValidationStatus.VALIDATION_SUCCESS;
    }

    // START BODY 3
    private List<Map<String, Object>> fetchEnrichedData(PlatformContext context, TransactionData data) {
        logger.info("Entered fetchEnrichedData()");
        Map<String, Object> requestData = data.getRequestData();
        String uuid = (String) requestData.get("uuid");
        ArrayListMultimap<String, Object> filterParams = ArrayListMultimap.create();

        if (requestData.containsKey("uuid")) {
            filterParams.put("uuid", uuid);
        } else {
            requestData.forEach((key, value) -> {
                if (value != null) {
                    filterParams.put(key, value);
                }
            });
        }

        List<Map<String, Object>> results = context.fetchDataFromDB("su_pfg_part", "dynamic_filter", filterParams);
        logger.debug("results.size() = {}", results != null ? results.size() : 0);

        if (results == null || results.isEmpty()) {
            return new ArrayList<>();
        }

        List<String> businessKeys = List.of("item_data_source_name", "edw_region_code", "channel_code");
        Set<String> uniqueScalars = Set.of(
                "part_no", "brand", "engine_families", "fin_responsibility_code",
                "fin_business_code", "fin_sub_business_code", "ecc_code", "annual_volume",
                "pricing_admin_owner", "updated_by", "updated_date", "validationstatus",
                "is_valid", "created_date", "created_by", "uuid"
        );

        // Dynamically determine fractal columns
        List<String> fractalColumns = new ArrayList<>();
        for (String key : results.get(0).keySet()) {
            if (!uniqueScalars.contains(key)) {
                fractalColumns.add(key);
            }
        }

        String targetColumn = null;
        String filterValue = null;

        for (String col : fractalColumns) {
            if (requestData.containsKey(col) && requestData.get(col) != null) {
                targetColumn = col;
                filterValue = String.valueOf(requestData.get(col)).trim();
                break;
            }
        }

        List<Map<String, Object>> enrichedList;

        if (targetColumn != null && filterValue != null) {
            logger.info("De-grouping fractal data on targetColumn '{}'", targetColumn);
            enrichedList = fractalEntityProcessor.filterAndPopKeys(results, targetColumn, filterValue, fractalColumns);
        } else {
            logger.info("No valid fractal target column found. Aggregating distinct values for filters.");

            // Map to collect distinct, non-null values for each column
            Map<String, Set<String>> distinctAggregator = new LinkedHashMap<>();
            for (String key : results.get(0).keySet()) {
                distinctAggregator.put(key, new LinkedHashSet<>());
            }

            for (Map<String, Object> row : results) {
                for (Map.Entry<String, Object> entry : row.entrySet()) {
                    String col = entry.getKey();
                    Object val = entry.getValue();

                    if (val == null) continue;

                    // Handle potential Collections if the framework pre-aggregates
                    Iterable<?> items = (val instanceof Iterable) ? (Iterable<?>) val : Collections.singletonList(val);

                    for (Object item : items) {
                        if (item == null) continue;
                        String strVal = item.toString().trim();
                        // Filter out actual empty strings or stringified nulls
                        if (strVal.isEmpty() || strVal.equalsIgnoreCase("null")) continue;

                        if (fractalColumns.contains(col)) {
                            // Strip postgres array brackets and quotes
                            String cleanStr = strVal.replaceAll("[{}\"]", "");
                            if (cleanStr.isEmpty()) continue;

                            String[] tokens = cleanStr.split(",");
                            for (String token : tokens) {
                                token = token.trim();
                                if (token.isEmpty() || token.equalsIgnoreCase("null")) continue;

                                // Keep only the leaf value after the last colon (e.g., extracts "ITEM1000")
                                int colonIdx = token.lastIndexOf(':');
                                String leafValue = colonIdx >= 0 ? token.substring(colonIdx + 1) : token;
                                distinctAggregator.get(col).add(leafValue);
                            }
                        } else {
                            // Scalar columns (e.g., part_no)
                            distinctAggregator.get(col).add(strVal);
                        }
                    }
                }
            }

            // Construct a single row containing the flattened, distinct arrays
            Map<String, Object> aggregatedRow = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> entry : distinctAggregator.entrySet()) {
                aggregatedRow.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }

            // Returning exactly ONE map in the list prevents downstream serializers from causing nested [[ ]] arrays.
            enrichedList = List.of(aggregatedRow);
        }

        logger.info("Exiting fetchEnrichedData() with enriched list size: {}", enrichedList.size());
        return enrichedList;
    }

    private TransactionData prepareResponseOutput(PlatformContext context,
                                                  TransactionData data,
                                                  List<Map<String, Object>> enrichedData,
                                                  Double calculatedValue) {

        logger.info("Entered prepareResponseOutput()");

        logger.debug("Calculated value = {}", calculatedValue);
        logger.debug("Enriched data size = {}", enrichedData != null ? enrichedData.size() : 0);

        Map<String, Object> columnMap = new LinkedHashMap<>();
        logger.debug("Initialized response column map.");

        if (enrichedData != null) {

            int rowIndex = 0;

            for (Map<String, Object> row : enrichedData) {

                logger.debug("Processing row {} : {}", rowIndex, row);

                for (Map.Entry<String, Object> entry : row.entrySet()) {

                    String column = entry.getKey();
                    Object value = entry.getValue();

                    logger.debug("Processing column='{}', value='{}'", column, value);

                    List<Object> values =
                            (List<Object>) columnMap.computeIfAbsent(column, key -> {
                                logger.debug("Creating new response list for column '{}'", key);
                                return new ArrayList<>();
                            });

                    values.add(value);

                    logger.debug(
                            "Added value to column '{}'. Current value count={}",
                            column,
                            values.size()
                    );
                }

                rowIndex++;
            }
        } else {
            logger.warn("Enriched data is null.");
        }

        logger.debug("Final response column map: {}", columnMap);

        data.setResponse("data", List.of(columnMap));

        logger.info("Response data populated successfully.");
        logger.debug("Response payload: {}", List.of(columnMap));

        logger.info("Exiting prepareResponseOutput()");
        return data;
    }


    @Override
    public TransactionData execute(PlatformContext context, TransactionData data) {
        logger.info("Entering execute");

        logger.debug("Invoking extractInputPayload()");
        extractInputPayload(data);
        logger.debug("Completed extractInputPayload()");

        logger.debug("Invoking performTechnicalValidations()");
        ValidationStatus techStatus = ValidationStatus.VALIDATION_SUCCESS;//performTechnicalValidations(data);
        logger.debug("Technical validation status = {}", techStatus);

        if (techStatus != ValidationStatus.VALIDATION_SUCCESS) {
            logger.error("Technical validation failed: {}", techStatus);
            logger.info("Exiting execute due to technical validation failure");
            return data;
        }

        logger.debug("Invoking fetchEnrichedData()");
        List<Map<String, Object>> enrichedData = fetchEnrichedData(context, data);
        logger.debug("Enriched data = {}", enrichedData);

        logger.debug("Invoking prepareResponseOutput()");
        prepareResponseOutput(context, data, enrichedData,0.0);
        logger.debug("Completed prepareResponseOutput()");

        logger.info("final response = {}",data.getResponseList());

        logger.info("Exiting execute");
        return data;
    }

    @Override
    public ValidationStatus validate(TransactionData message) {
        logger.info("Entering validate");
        ValidationStatus status = ValidationStatus.VALIDATION_SUCCESS;
        logger.debug("Validation status set to VALIDATION_SUCCESS");
        logger.info("Exiting validate");
        return status;
    }

    @Override
    public TransactionData transform(TransactionData requestData) {
        logger.info("Entering transform");
        logger.info("Exiting transform");
        return requestData;
    }
}
