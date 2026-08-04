package com.sim.spriced.application.services;

import com.sim.spriced.platform.BusinessInterface.ApplicationInterface;
import com.sim.spriced.platform.BusinessInterface.PlatformContext;
import com.sim.spriced.platform.BusinessInterface.TransactionData;
import com.sim.spriced.platform.commons_management_layer.Enums.ValidationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service("PFGService/1.0")
public class PFGService implements ApplicationInterface {

    @Autowired
    FractalEntityProcessor fractalEntityProcessor;
    private static final Logger logger = LoggerFactory.getLogger(PFGService.class);

    @Override
    public TransactionData execute(PlatformContext context, TransactionData data) {
        logger.info("Method execute has been invoked");
        List<String> businessKeys = List.of("item_data_source_name", "edw_region_code", "channel_code");
        Set<String> uniqueScalars = Set.of("part_no", "brand", "engine_families", "fin_responsibility_code", "fin_business_code", "fin_sub_business_code", "ecc_code", "annual_volume", "pricing_admin_owner", "updated_by", "updated_date", "validationstatus", "is_valid", "created_date", "created_by", "uuid");
        return fractalEntityProcessor.upsert(context, data, "su_pfg_part", "part_no", businessKeys, uniqueScalars);
    }

    @Override
    public ValidationStatus validate(TransactionData message) {return ValidationStatus.VALIDATION_SUCCESS;}

    @Override
    public TransactionData transform(TransactionData requestData) {return requestData;}
}