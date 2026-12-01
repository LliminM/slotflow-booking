package com.wayn.domain.goods.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.wayn.data.redis.manager.CacheGuardClient;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.entity.GoodsAttribute;
import com.wayn.domain.api.goods.entity.GoodsProduct;
import com.wayn.domain.api.goods.response.GoodsDetailResponseVO;
import com.wayn.domain.api.goods.response.SpecificationVO;
import com.wayn.domain.api.goods.service.IGoodsAttributeService;
import com.wayn.domain.api.goods.service.IGoodsProductService;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.goods.service.IGoodsSpecificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Function;

import static com.wayn.data.redis.constant.RedisKeyEnum.GOODS_DETAIL_CACHE;
import static com.wayn.data.redis.constant.RedisKeyEnum.GOODS_DETAIL_LOCK;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GoodsDetailServiceImplTest {

    @Mock
    private IGoodsService goodsService;
    @Mock
    private IGoodsSpecificationService goodsSpecificationService;
    @Mock
    private IGoodsProductService goodsProductService;
    @Mock
    private IGoodsAttributeService goodsAttributeService;
    @Mock
    private CacheGuardClient cacheGuardClient;

    @Test
    void getGoodsDetailDataReturnsCachedValueWithoutQueryingDatabase() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        GoodsDetailServiceImpl service = new GoodsDetailServiceImpl(goodsService, goodsSpecificationService,
                goodsProductService, goodsAttributeService, executor, cacheGuardClient);
        GoodsDetailResponseVO cached = new GoodsDetailResponseVO();
        when(cacheGuardClient.queryWithMutex(
                eq(GOODS_DETAIL_CACHE.getKey(1L)),
                eq(GOODS_DETAIL_LOCK.getKey(1L)),
                isNull(),
                eq(1L),
                any(),
                eq(GOODS_DETAIL_CACHE.getExpireSecond()))).thenReturn(cached);

        GoodsDetailResponseVO result = service.getGoodsDetailData(1L);

        assertSame(cached, result);
        verify(goodsService, never()).getById(1L);
        verify(executor, never()).submit(any(FutureTask.class));
    }

    @Test
    void getGoodsDetailDataLoadsFromDatabaseThroughCacheGuard() {
        DirectThreadPoolTaskExecutor executor = new DirectThreadPoolTaskExecutor();
        GoodsDetailServiceImpl service = new GoodsDetailServiceImpl(goodsService, goodsSpecificationService,
                goodsProductService, goodsAttributeService, executor, cacheGuardClient);
        Goods goods = new Goods();
        goods.setId(2L);
        List<SpecificationVO> specifications = List.of(new SpecificationVO());
        List<GoodsProduct> products = List.of(new GoodsProduct());
        List<GoodsAttribute> attributes = List.of(new GoodsAttribute());

        when(cacheGuardClient.queryWithMutex(
                eq(GOODS_DETAIL_CACHE.getKey(2L)),
                eq(GOODS_DETAIL_LOCK.getKey(2L)),
                isNull(),
                eq(2L),
                any(),
                eq(GOODS_DETAIL_CACHE.getExpireSecond())))
                .thenAnswer(invocation -> invocation.<Function<Long, GoodsDetailResponseVO>>getArgument(4).apply(2L));
        when(goodsService.getById(2L)).thenReturn(goods);
        when(goodsSpecificationService.getSpecificationVOList(2L)).thenReturn(specifications);
        when(goodsProductService.list(org.mockito.ArgumentMatchers.<Wrapper<GoodsProduct>>any())).thenReturn(products);
        when(goodsAttributeService.list(org.mockito.ArgumentMatchers.<Wrapper<GoodsAttribute>>any())).thenReturn(attributes);

        GoodsDetailResponseVO result = service.getGoodsDetailData(2L);

        assertSame(goods, result.getInfo());
        assertSame(specifications, result.getSpecificationList());
        assertSame(products, result.getProductList());
        assertSame(attributes, result.getAttributes());
    }

    @Test
    void getGoodsDetailDataReturnsNullWhenGoodsMissingToEnablePenetrationGuard() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        GoodsDetailServiceImpl service = new GoodsDetailServiceImpl(goodsService, goodsSpecificationService,
                goodsProductService, goodsAttributeService, executor, cacheGuardClient);
        when(cacheGuardClient.queryWithMutex(
                eq(GOODS_DETAIL_CACHE.getKey(404L)),
                eq(GOODS_DETAIL_LOCK.getKey(404L)),
                isNull(),
                eq(404L),
                any(),
                eq(GOODS_DETAIL_CACHE.getExpireSecond())))
                .thenAnswer(invocation -> invocation.<Function<Long, GoodsDetailResponseVO>>getArgument(4).apply(404L));
        when(goodsService.getById(404L)).thenReturn(null);

        assertNull(service.getGoodsDetailData(404L));
        verify(executor, never()).submit(any(FutureTask.class));
    }

    private static final class DirectThreadPoolTaskExecutor extends ThreadPoolTaskExecutor {

        @Override
        public <T> java.util.concurrent.Future<T> submit(Callable<T> task) {
            FutureTask<T> futureTask = new FutureTask<>(task);
            futureTask.run();
            return futureTask;
        }

        @Override
        public java.util.concurrent.Future<?> submit(Runnable task) {
            FutureTask<?> futureTask = new FutureTask<>(task, null);
            futureTask.run();
            return futureTask;
        }
    }
}
