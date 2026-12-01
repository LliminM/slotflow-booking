package com.wayn.domain.promotion.support.coupon;

import cn.hutool.core.date.DateUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.domain.api.common.TradeLockSupport;
import com.wayn.domain.api.promotion.entity.ShopCoupon;
import com.wayn.domain.api.promotion.entity.ShopMemberCoupon;
import com.wayn.domain.api.promotion.mapper.ShopCouponMapper;
import com.wayn.domain.api.promotion.request.CouponReceiveReqVO;
import com.wayn.domain.api.promotion.request.ShopCouponGiveUserReqVO;
import com.wayn.domain.api.promotion.service.ShopMemberCouponService;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Date;

/**
 * 优惠券领取支撑服务。
 * 负责用户领券和后台发券流程，并通过用户维度分布式锁和数据库条件更新控制并发超发。
 *
 * <p>并发修复说明：原实现将 {@code @Transactional} 加在 {@link #receive} 方法外层，导致分布式锁在事务提交前释放，
 * 并发线程可能读取到未提交数据引发重复领券；现改为“锁外置 + 锁内 {@link TransactionTemplate} 编程式事务提交”。
 */
@Service
public class CouponAcquireSupport {

    private final ShopCouponMapper shopCouponMapper;
    private final ShopMemberCouponService shopMemberCouponService;
    private final TradeLockSupport tradeLockSupport;
    private final ShopMemberCouponAssembler shopMemberCouponAssembler;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public CouponAcquireSupport(ShopCouponMapper shopCouponMapper,
                                ShopMemberCouponService shopMemberCouponService,
                                TradeLockSupport tradeLockSupport,
                                ShopMemberCouponAssembler shopMemberCouponAssembler,
                                PlatformTransactionManager platformTransactionManager) {
        this(shopCouponMapper, shopMemberCouponService, tradeLockSupport, shopMemberCouponAssembler,
                platformTransactionManager == null ? null : new TransactionTemplate(platformTransactionManager));
    }

    CouponAcquireSupport(ShopCouponMapper shopCouponMapper,
                         ShopMemberCouponService shopMemberCouponService,
                         TradeLockSupport tradeLockSupport,
                         ShopMemberCouponAssembler shopMemberCouponAssembler,
                         TransactionTemplate transactionTemplate) {
        this.shopCouponMapper = shopCouponMapper;
        this.shopMemberCouponService = shopMemberCouponService;
        this.tradeLockSupport = tradeLockSupport;
        this.shopMemberCouponAssembler = shopMemberCouponAssembler;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 后台给指定用户发券。
     *
     * @param reqVO 发券请求
     */
    public void giveUser(ShopCouponGiveUserReqVO reqVO) {
        ShopCoupon shopCoupon = shopCouponMapper.selectById(reqVO.getCouponId());
        validateCouponExists(shopCoupon);
        if (DateUtil.compare(shopCoupon.getExpireTime(), new Date()) < 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR.getCode(), "优惠券已经过期");
        }
        shopMemberCouponService.save(shopMemberCouponAssembler.build(shopCoupon, reqVO.getUserId()));
    }

    /**
     * 用户主动领券。
     * 必须先获取用户+券模板维度分布式锁，再在锁内开启并提交数据库事务，保证事务提交后才释放锁。
     *
     * @param reqVO  领券请求
     * @param userId 用户 ID
     * @return 是否领取成功
     */
    public Boolean receive(CouponReceiveReqVO reqVO, Long userId) {
        Integer couponId = reqVO.getCouponId();
        String lockKey = RedisKeyEnum.COUPON_RECEIVE_LOCK.getKey(userId + ":" + couponId);
        return tradeLockSupport.executeWithLock(lockKey, null,
                () -> new BusinessException(ReturnCodeEnum.ERROR, "领取过于频繁，请稍后重试"),
                () -> executeReceiveInTransaction(couponId, userId));
    }

    private Boolean executeReceiveInTransaction(Integer couponId, Long userId) {
        if (transactionTemplate == null) {
            return doReceive(couponId, userId);
        }
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> doReceive(couponId, userId)));
    }

    private Boolean doReceive(Integer couponId, Long userId) {
        ShopCoupon shopCoupon = shopCouponMapper.selectById(couponId);
        validateCouponExists(shopCoupon);
        if (shopCoupon.getStatus() != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "优惠券未上架");
        }
        if (DateUtil.compare(shopCoupon.getExpireTime(), new Date()) < 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "优惠券已过期");
        }

        long existsCount = shopMemberCouponService.count(Wrappers.lambdaQuery(ShopMemberCoupon.class)
                .eq(ShopMemberCoupon::getUserId, userId)
                .eq(ShopMemberCoupon::getCouponId, couponId));
        if (existsCount > 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "优惠券已经领过了");
        }

        // 数据库条件更新是最后一道防线，只有库存未领完时才允许递增 receive_num。
        int updated = shopCouponMapper.updateReceiveNum(couponId);
        if (updated == 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "优惠券已经领完啦");
        }
        return shopMemberCouponService.save(shopMemberCouponAssembler.build(shopCoupon, Math.toIntExact(userId)));
    }

    /**
     * 校验优惠券模板必须存在。
     *
     * @param shopCoupon 优惠券模板
     */
    private void validateCouponExists(ShopCoupon shopCoupon) {
        if (shopCoupon == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR.getCode(), "优惠券不存在");
        }
    }
}
