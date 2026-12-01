package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.entity.ShopVerificationFlow;
import com.wayn.domain.api.fulfillment.request.VerifyCodeReqVO;
import com.wayn.domain.api.fulfillment.response.ClerkTodayBoardResVO;
import com.wayn.domain.api.fulfillment.response.VerifyResultResVO;

import java.time.LocalDate;

/**
 * 门店店员核销与当日排桌看板服务接口。
 */
public interface IClerkVerificationService {

    /**
     * 一次性到店扫码/输码核销（四重防错 + 分布式锁外置 + 双状态机 CAS + 唯一核销流水 + BitMap 打卡）。
     */
    VerifyResultResVO verifyByCode(Long clerkUserId, Long clerkBoundStoreId, VerifyCodeReqVO reqVO);

    /**
     * 查询门店指定日期的预约排桌与核销统计看板。
     */
    ClerkTodayBoardResVO getStoreBoard(Long storeId, LocalDate date);

    /**
     * 分页查询本店核销明细流水。
     */
    IPage<ShopVerificationFlow> listVerificationFlows(Page<ShopVerificationFlow> page, Long storeId, LocalDate date);

    /**
     * 读取用户指定月份（yyyyMM）的到店核销打卡天数（基于 Redis BitMap）。
     */
    long getUserMonthlyCheckinDays(Long userId, String yearMonth);
}
