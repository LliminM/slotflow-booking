package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalTime;

/**
 * 门店时段模板新增/编辑请求参数。
 */
@Data
public class SlotTemplateSaveReqVO {

    private Long id;

    @NotNull(message = "门店ID不能为空")
    private Long storeId;

    @NotBlank(message = "时段编码不能为空")
    private String slotCode;

    @NotBlank(message = "时段名称不能为空")
    private String slotName;

    @NotNull(message = "开始时间不能为空")
    private LocalTime startTime;

    @NotNull(message = "结束时间不能为空")
    private LocalTime endTime;

    /**
     * 0-全周通用 1-工作日 2-周末节假日
     */
    private Integer dayType;

    @NotNull(message = "默认开放名额不能为空")
    @Min(value = 1, message = "默认开放名额必须大于0")
    private Integer defaultCapacity;

    private Integer status;
}
