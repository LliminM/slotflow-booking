package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 店员扫码/输码核销请求参数。
 */
@Data
public class VerifyCodeReqVO {

    @NotBlank(message = "核销码不能为空")
    private String verifyCode;

    /**
     * 仅总部超级管理员（未绑定 storeId）代核销时可显式指定；普通店员强制使用账号绑定门店
     */
    private Long storeId;

    private String remark;
}
