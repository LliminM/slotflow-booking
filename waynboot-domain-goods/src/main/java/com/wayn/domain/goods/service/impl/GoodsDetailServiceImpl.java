package com.wayn.domain.goods.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wayn.data.redis.manager.CacheGuardClient;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.entity.GoodsAttribute;
import com.wayn.domain.api.goods.entity.GoodsProduct;
import com.wayn.domain.api.goods.response.GoodsDetailResponseVO;
import com.wayn.domain.api.goods.response.SpecificationVO;
import com.wayn.domain.api.goods.service.IGoodsAttributeService;
import com.wayn.domain.api.goods.service.IGoodsDetailService;
import com.wayn.domain.api.goods.service.IGoodsProductService;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.goods.service.IGoodsSpecificationService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static com.wayn.data.redis.constant.RedisKeyEnum.GOODS_DETAIL_CACHE;
import static com.wayn.data.redis.constant.RedisKeyEnum.GOODS_DETAIL_LOCK;

/**
 * 商品详情查询服务。
 * 面向移动端高频详情读请求，接入 {@link CacheGuardClient} 实现防缓存穿透（空值哨兵）、
 * 防缓存击穿（互斥锁重建）和防缓存雪崩（随机 TTL 抖动），缓存未命中时并发聚合商品、规格、货品和属性。
 */
@Slf4j
@Service
@AllArgsConstructor
public class GoodsDetailServiceImpl implements IGoodsDetailService {

    private final IGoodsService iGoodsService;
    private final IGoodsSpecificationService iGoodsSpecificationService;
    private final IGoodsProductService iGoodsProductService;
    private final IGoodsAttributeService iGoodsAttributeService;
    private final ThreadPoolTaskExecutor commonThreadPoolTaskExecutor;
    private final CacheGuardClient cacheGuardClient;

    /**
     * 获取商品详情聚合数据。
     * 商品详情包含库存列表，因此下单扣减、取消回补和管理端商品编辑后必须主动失效该缓存。
     *
     * @param goodsId 商品 ID
     * @return 商品详情聚合数据，商品不存在时返回 null（并写入空值防穿透）
     */
    @Override
    public GoodsDetailResponseVO getGoodsDetailData(Long goodsId) {
        return cacheGuardClient.queryWithMutex(
                GOODS_DETAIL_CACHE.getKey(goodsId),
                GOODS_DETAIL_LOCK.getKey(goodsId),
                null,
                goodsId,
                this::loadGoodsDetailFromDatabase,
                GOODS_DETAIL_CACHE.getExpireSecond());
    }

    private GoodsDetailResponseVO loadGoodsDetailFromDatabase(Long goodsId) {
        Goods goods = iGoodsService.getById(goodsId);
        if (goods == null) {
            return null;
        }
        GoodsDetailResponseVO responseVO = new GoodsDetailResponseVO();
        Callable<List<SpecificationVO>> specificationCall = () -> iGoodsSpecificationService.getSpecificationVOList(goodsId);
        Callable<List<GoodsProduct>> productCall = () -> iGoodsProductService.list(new QueryWrapper<GoodsProduct>().eq("goods_id", goodsId));
        Callable<List<GoodsAttribute>> attrCall = () -> iGoodsAttributeService.list(new QueryWrapper<GoodsAttribute>().eq("goods_id", goodsId));

        FutureTask<List<SpecificationVO>> specificationTask = new FutureTask<>(specificationCall);
        FutureTask<List<GoodsProduct>> productTask = new FutureTask<>(productCall);
        FutureTask<List<GoodsAttribute>> attrTask = new FutureTask<>(attrCall);
        commonThreadPoolTaskExecutor.submit(specificationTask);
        commonThreadPoolTaskExecutor.submit(productTask);
        commonThreadPoolTaskExecutor.submit(attrTask);
        try {
            responseVO.setInfo(goods);
            responseVO.setProductList(productTask.get());
            responseVO.setSpecificationList(specificationTask.get());
            responseVO.setAttributes(attrTask.get());
            return responseVO;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("商品详情查询被中断", e);
        } catch (ExecutionException e) {
            throw new RuntimeException("商品详情查询失败", e);
        }
    }
}
