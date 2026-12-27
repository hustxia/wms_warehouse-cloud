package com.wms_warehouse.pda.client;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** V3.2 F-10：PDA 盲盘/动态盘点录实盘，经签名调库存域内部入口（PDA 不直接写库存库）。 */
@FeignClient(name = "wms-inventory", path = "/internal/pda", configuration = InternalCallConfig.class)
public interface StocktakeClient {

    @PostMapping("/stocktake-count")
    Result<Map<String, Object>> count(@RequestBody Map<String, Object> body);

    default Map<String, Object> countItem(Map<String, Object> body) {
        try {
            Result<Map<String, Object>> res = count(body);
            if (res == null || res.getCode() != 200) {
                throw new BusinessException(res == null ? 40000 : res.getCode(),
                        res == null ? "盘点服务无响应" : res.getMsg());
            }
            return res.getData() == null ? Map.of() : res.getData();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(40000, "盘点服务调用失败：" + e.getMessage());
        }
    }
}
