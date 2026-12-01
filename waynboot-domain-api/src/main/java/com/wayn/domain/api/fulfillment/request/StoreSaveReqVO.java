package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 门店新增/编辑请求参数。
 */
@Data
public class StoreSaveReqVO {

    private Long id;

    @NotBlank(message = "门店编码不能为空")
    private String storeCode;

    @NotBlank(message = "门店名称不能为空")
    private String name;

    private String city;

    @NotBlank(message = "门店地址不能为空")
    private String address;

    private String phone;

    @NotNull(message = "经度不能为空")
    private BigDecimal longitude;

    @NotNull(message = "纬度不能为空")
    private BigDecimal latitude;

    private String businessHours;

    /**
     * 1-营业中 0-停用
     */
    private Integer status;
}
