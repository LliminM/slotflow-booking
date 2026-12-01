package com.wayn.mobile.api.controller.fulfillment;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.request.NearbyStoreQueryReqVO;
import com.wayn.domain.api.fulfillment.response.NearbyStoreResVO;
import com.wayn.domain.api.fulfillment.response.StoreSlotsDetailResVO;
import com.wayn.domain.api.fulfillment.service.IStoreBrowseService;
import com.wayn.util.util.ip.IpUtils;
import com.wayn.util.util.R;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

/**
 * 顾客端 - 附近有空位门店发现与分时余量查询接口（支持匿名浏览，登录后可按套餐券过滤适用门店）。
 */
@RestController
@AllArgsConstructor
@RequestMapping("fulfillment/stores")
public class MobileStoreBrowseController {

    private final IStoreBrowseService storeBrowseService;

    /**
     * 基于 Redis GEO + Pipeline 按距离搜索附近可预约门店及目标日期剩余名额。
     */
    @GetMapping("nearby")
    public R<IPage<NearbyStoreResVO>> nearby(NearbyStoreQueryReqVO query) {
        Long userId = resolveCurrentUserIdOrNull();
        return R.success(storeBrowseService.searchNearbyStores(query, userId));
    }

    /**
     * 查询门店静态基础档案（布隆防穿透 + 互斥锁防击穿 + HyperLogLog 日 UV）。
     */
    @GetMapping("{storeId}")
    public R<ShopStore> detail(@PathVariable Long storeId, HttpServletRequest request) {
        return R.success(storeBrowseService.getStoreDetailCached(storeId, resolveVisitorKey(request)));
    }

    /**
     * 查询门店某日分时可约余量（动静分离缓存 + 逻辑过期防击穿 + Pipeline 实时余量合并）。
     */
    @GetMapping("{storeId}/slots")
    public R<StoreSlotsDetailResVO> slots(
            @PathVariable Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            HttpServletRequest request) {
        return R.success(storeBrowseService.getStoreSlots(storeId, date, resolveVisitorKey(request)));
    }

    private Long resolveCurrentUserIdOrNull() {
        try {
            return StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String resolveVisitorKey(HttpServletRequest request) {
        Long userId = resolveCurrentUserIdOrNull();
        if (userId != null) {
            return "U:" + userId;
        }
        return "IP:" + IpUtils.getIpAddr(request);
    }
}
