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

import java.util.List;
import java.util.Map;

@Service("test/1.0")
public class TestTest implements ApplicationInterface {

    @Autowired
    FractalEntityProcessor fractalEntityProcessor;
    private static final Logger log = LoggerFactory.getLogger(TestTest.class);


    private static final Logger logger = LoggerFactory.getLogger(TestTest.class);

    @Override
    public TransactionData execute(PlatformContext context, TransactionData data) {
        logger.info("Executing fractal upsert for part_pricing_details");

        final List<String> FRACTAL_COLUMNS = List.of(
                "item_dsn",
                "region_code",
                "channel_code",
                "current_price",
                "future_price",
                "current_pvc",
                "future_pvc",
                "pricing_action",
                "price_list",
                "new_effective_date"
        );

        ArrayListMultimap<String, Object> params = ArrayListMultimap.create();
        log.info("Created params={}", params);
//        params.put("uuid","12bfb16d-f6d8-433f-b052-6498117781e6");
     params.put("uuid",null);
        log.info("Added primary key filter. params={}", params);

        context.streamDataFromDB("part_pricing_details","dynamic_filter",params,
                fetchedRecords -> {
//                    log.info("fetchedRecords = {}",fetchedRecords);
                    List<Map<String, Object>> maps = fractalEntityProcessor.filterAndPopKeys(fetchedRecords,"price_list","PL_US",FRACTAL_COLUMNS);
                    log.info("maps = {}",maps.size());
                });

        // Pass context, data, table name, business primary key, and the fractal hierarchy list
//        return fractalEntityProcessor.upsert(
//                context,
//                data,
//                "part_pricing_details",
//                "part_no",
//                FRACTAL_COLUMNS
//        );
        return data;
    }

    @Override
    public ValidationStatus validate(TransactionData message) {
        return ValidationStatus.VALIDATION_SUCCESS;
    }

    @Override
    public TransactionData transform(TransactionData requestData) {
        return requestData;
    }
}