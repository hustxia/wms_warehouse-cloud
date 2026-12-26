package com.wms_warehouse.dto.biz;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** V1.2 移库执行请求：幂等键必填，单据 ID 走路径。 */
@Data
public class TransferExecuteRequest {

    @NotBlank(message = "requestId 不能为空")
    private String requestId;
}
