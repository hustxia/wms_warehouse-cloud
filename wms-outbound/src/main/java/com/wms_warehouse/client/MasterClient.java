package com.wms_warehouse.client;

import com.wms_warehouse.common.api.SkuInfo;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.result.ResultCode;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * V3.3 主数据内部接口：开放接口按 SKU 编码校验。
 *
 * <p>外部系统只知道自己的商品编码，不知道 WMS 内部雪花 ID，所以必须能按编码查；
 * 查不到直接拒单，不能让错编码的单据带着 NULL sku_id 进库。
 */
@FeignClient(name = "wms-master", path = "/internal/master", configuration = InternalCallConfig.class)
public interface MasterClient {

    @GetMapping("/sku/by-code/{skuCode}")
    Result<SkuInfo> skuByCode(@PathVariable("skuCode") String skuCode);

    default SkuInfo requireSkuByCode(String skuCode) {
        Result<SkuInfo> result;
        try {
            result = skuByCode(skuCode);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "主数据服务调用失败：" + e.getMessage());
        }
        if (result == null || result.getCode() != ResultCode.SUCCESS.getCode() || result.getData() == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SKU 编码不存在：" + skuCode);
        }
        return result.getData();
    }
}
