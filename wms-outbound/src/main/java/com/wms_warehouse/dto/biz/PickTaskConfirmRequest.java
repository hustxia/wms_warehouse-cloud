package com.wms_warehouse.dto.biz;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** V1.2 拣货任务确认请求。 */
@Data
public class PickTaskConfirmRequest {

    @NotBlank(message = "requestId 不能为空")
    private String requestId;
}
