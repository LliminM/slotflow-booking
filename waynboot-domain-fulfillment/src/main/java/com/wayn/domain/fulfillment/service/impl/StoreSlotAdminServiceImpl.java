package com.wayn.domain.fulfillment.service.impl;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlotTemplate;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotTemplateMapper;
import com.wayn.domain.api.fulfillment.request.SlotAdjustReqVO;
import com.wayn.domain.api.fulfillment.request.SlotReleaseReqVO;
import com.wayn.domain.api.fulfillment.request.SlotTemplateSaveReqVO;
import com.wayn.domain.api.fulfillment.response.SlotReleaseResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.fulfillment.service.IStoreSlotAdminService;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.message.core.constant.MQConstants;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 门店分时排班模板与容量放号管理服务实现。
 * 负责日常时段模板维护、按日期范围幂等批量放号、定时自动放号及单时段临时调容/关停，并同步维护 Redis 剩余名额快照。
 */
@Slf4j
@Service
public class StoreSlotAdminServiceImpl implements IStoreSlotAdminService {

    private static final int MAX_RELEASE_SPAN_DAYS = 31;
    private static final int DAY_TYPE_ALL = 0;
    private static final int DAY_TYPE_WEEKDAY = 1;
    private static final int DAY_TYPE_WEEKEND = 2;

    private final ShopStoreMapper shopStoreMapper;
    private final ShopStoreSlotTemplateMapper templateMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final StoreCacheSyncSupport storeCacheSyncSupport;
    private final IFulfillmentOutboxPublisher outboxPublisher;

    @Autowired
    public StoreSlotAdminServiceImpl(ShopStoreMapper shopStoreMapper,
                                     ShopStoreSlotTemplateMapper templateMapper,
                                     ShopStoreSlotMapper slotMapper,
                                     StoreCacheSyncSupport storeCacheSyncSupport,
                                     ObjectProvider<IFulfillmentOutboxPublisher> outboxPublisherProvider) {
        this(shopStoreMapper, templateMapper, slotMapper, storeCacheSyncSupport,
                outboxPublisherProvider == null ? null : outboxPublisherProvider.getIfAvailable());
    }

    public StoreSlotAdminServiceImpl(ShopStoreMapper shopStoreMapper,
                                     ShopStoreSlotTemplateMapper templateMapper,
                                     ShopStoreSlotMapper slotMapper,
                                     StoreCacheSyncSupport storeCacheSyncSupport) {
        this(shopStoreMapper, templateMapper, slotMapper, storeCacheSyncSupport, (IFulfillmentOutboxPublisher) null);
    }

    StoreSlotAdminServiceImpl(ShopStoreMapper shopStoreMapper,
                              ShopStoreSlotTemplateMapper templateMapper,
                              ShopStoreSlotMapper slotMapper,
                              StoreCacheSyncSupport storeCacheSyncSupport,
                              IFulfillmentOutboxPublisher outboxPublisher) {
        this.shopStoreMapper = shopStoreMapper;
        this.templateMapper = templateMapper;
        this.slotMapper = slotMapper;
        this.storeCacheSyncSupport = storeCacheSyncSupport;
        this.outboxPublisher = outboxPublisher;
    }

    @Override
    public List<ShopStoreSlotTemplate> listTemplates(Long storeId) {
        return templateMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlotTemplate.class)
                .eq(ShopStoreSlotTemplate::getStoreId, storeId)
                .orderByAsc(ShopStoreSlotTemplate::getStartTime));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ShopStoreSlotTemplate saveTemplate(SlotTemplateSaveReqVO reqVO) {
        requireActiveStore(reqVO.getStoreId());
        validateTemplateTimes(reqVO);

        ShopStoreSlotTemplate template = new ShopStoreSlotTemplate();
        copyTemplateFields(reqVO, template);
        template.setDayType(reqVO.getDayType() == null ? DAY_TYPE_ALL : reqVO.getDayType());
        template.setStatus(reqVO.getStatus() == null ? 1 : reqVO.getStatus());
        Date now = new Date();
        template.setCreateTime(now);
        template.setUpdateTime(now);
        templateMapper.insert(template);
        return template;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ShopStoreSlotTemplate updateTemplate(SlotTemplateSaveReqVO reqVO) {
        if (reqVO.getId() == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "模板ID不能为空");
        }
        validateTemplateTimes(reqVO);
        ShopStoreSlotTemplate existing = templateMapper.selectById(reqVO.getId());
        if (existing == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "排班模板不存在");
        }
        copyTemplateFields(reqVO, existing);
        if (reqVO.getDayType() != null) {
            existing.setDayType(reqVO.getDayType());
        }
        if (reqVO.getStatus() != null) {
            existing.setStatus(reqVO.getStatus());
        }
        existing.setUpdateTime(new Date());
        templateMapper.updateById(existing);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteTemplate(Long templateId) {
        templateMapper.deleteById(templateId);
    }

    @Override
    public SlotReleaseResVO releaseSlots(SlotReleaseReqVO reqVO) {
        requireActiveStore(reqVO.getStoreId());
        LocalDate startDate = reqVO.getStartDate();
        LocalDate endDate = reqVO.getEndDate();
        if (endDate.isBefore(startDate)) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "结束日期不能早于开始日期");
        }
        long spanDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
        if (spanDays > MAX_RELEASE_SPAN_DAYS) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "单次批量放号跨度不能超过 31 天");
        }

        List<ShopStoreSlotTemplate> templates = templateMapper.selectList(
                Wrappers.lambdaQuery(ShopStoreSlotTemplate.class)
                        .eq(ShopStoreSlotTemplate::getStoreId, reqVO.getStoreId())
                        .eq(ShopStoreSlotTemplate::getStatus, 1)
                        .orderByAsc(ShopStoreSlotTemplate::getStartTime));

        int createdCount = 0;
        int skippedCount = 0;
        for (LocalDate date = startDate; !date.isAfter(endDate); date = date.plusDays(1)) {
            boolean dateCreated = false;
            for (ShopStoreSlotTemplate template : templates) {
                if (!matchesDayType(date, template.getDayType())) {
                    continue;
                }
                ShopStoreSlot existing = slotMapper.selectOne(Wrappers.lambdaQuery(ShopStoreSlot.class)
                        .eq(ShopStoreSlot::getStoreId, reqVO.getStoreId())
                        .eq(ShopStoreSlot::getSlotDate, date)
                        .eq(ShopStoreSlot::getStartTime, template.getStartTime())
                        .last("limit 1"));
                if (existing != null) {
                    skippedCount++;
                    storeCacheSyncSupport.syncSlotRemainCounter(existing);
                    continue;
                }

                ShopStoreSlot slot = buildSlotFromTemplate(reqVO.getStoreId(), date, template);
                try {
                    slotMapper.insert(slot);
                    storeCacheSyncSupport.syncSlotRemainCounter(slot);
                    createdCount++;
                    dateCreated = true;
                } catch (DuplicateKeyException e) {
                    // 并发放号时依赖 uk_store_date_time 兜底幂等跳过
                    skippedCount++;
                }
            }
            if (dateCreated) {
                storeCacheSyncSupport.evictStoreDateSlotsStaticCache(reqVO.getStoreId(), date);
            }
        }
        return SlotReleaseResVO.builder()
                .storeId(reqVO.getStoreId())
                .startDate(startDate)
                .endDate(endDate)
                .createdCount(createdCount)
                .skippedCount(skippedCount)
                .build();
    }

    @Override
    public int releaseFutureSlotsForAllStores(int daysAhead) {
        int safeDays = Math.max(1, Math.min(daysAhead, MAX_RELEASE_SPAN_DAYS));
        LocalDate start = LocalDate.now();
        LocalDate end = start.plusDays(safeDays - 1L);
        List<ShopStore> activeStores = shopStoreMapper.selectList(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getDelFlag, false)
                .eq(ShopStore::getStatus, 1));
        int totalCreated = 0;
        for (ShopStore store : activeStores) {
            SlotReleaseReqVO reqVO = new SlotReleaseReqVO();
            reqVO.setStoreId(store.getId());
            reqVO.setStartDate(start);
            reqVO.setEndDate(end);
            SlotReleaseResVO result = releaseSlots(reqVO);
            totalCreated += result.getCreatedCount();
        }
        log.info("全门店未来 {} 天自动放号完成, activeStores={}, totalCreated={}", safeDays, activeStores.size(), totalCreated);
        return totalCreated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ShopStoreSlot adjustSlot(Long slotId, SlotAdjustReqVO reqVO) {
        ShopStoreSlot slot = slotMapper.selectById(slotId);
        if (slot == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "时段记录不存在");
        }
        int oldTotal = slot.getTotalCapacity() == null ? 0 : slot.getTotalCapacity();
        int booked = slot.getBookedCount() == null ? 0 : slot.getBookedCount();
        if (reqVO.getTotalCapacity() != null) {
            if (reqVO.getTotalCapacity() < booked) {
                throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR,
                        "调整后的总名额(" + reqVO.getTotalCapacity() + ")不能低于已预约数(" + booked + ")");
            }
            slot.setTotalCapacity(reqVO.getTotalCapacity());
        }
        if (reqVO.getStatus() != null) {
            if (reqVO.getStatus() != 0 && reqVO.getStatus() != 1) {
                throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "时段状态仅支持 0 或 1");
            }
            slot.setStatus(reqVO.getStatus());
        }
        slot.setUpdateTime(new Date());
        slotMapper.updateById(slot);

        // 商家临时加号且时段开放时，写入 Outbox 事件自动触发候补队列顺延转正
        int addedCapacity = (slot.getTotalCapacity() == null ? 0 : slot.getTotalCapacity()) - oldTotal;
        if (outboxPublisher != null && Objects.equals(slot.getStatus(), 1) && addedCapacity > 0) {
            for (int i = 0; i < addedCapacity; i++) {
                String msgKey = "WAITLIST_PROMOTE:ADJUST:" + slot.getId() + ":" + System.currentTimeMillis() + ":" + i;
                outboxPublisher.saveOutboxMessage(
                        msgKey,
                        LocalMessageTopics.RESERVATION_WAITLIST_PROMOTE,
                        String.valueOf(slot.getId()),
                        MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                        MQConstants.FULFILLMENT_WAITLIST_ROUTING,
                        JSON.toJSONString(Map.of("slotId", slot.getId(), "storeId", slot.getStoreId(),
                                "triggerType", "ADMIN_ADD_CAPACITY")),
                        0);
            }
        }

        storeCacheSyncSupport.syncSlotRemainCounter(slot);
        storeCacheSyncSupport.evictStoreDateSlotsStaticCache(slot.getStoreId(), slot.getSlotDate());
        return slot;
    }

    @Override
    public List<ShopStoreSlot> listStoreSlots(Long storeId, LocalDate startDate, LocalDate endDate) {
        return slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .eq(ShopStoreSlot::getStoreId, storeId)
                .ge(startDate != null, ShopStoreSlot::getSlotDate, startDate)
                .le(endDate != null, ShopStoreSlot::getSlotDate, endDate)
                .orderByAsc(ShopStoreSlot::getSlotDate, ShopStoreSlot::getStartTime));
    }

    private void requireActiveStore(Long storeId) {
        ShopStore store = shopStoreMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getId, storeId)
                .eq(ShopStore::getDelFlag, false));
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "门店不存在");
        }
    }

    private void validateTemplateTimes(SlotTemplateSaveReqVO reqVO) {
        if (!reqVO.getEndTime().isAfter(reqVO.getStartTime())) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "时段结束时间必须晚于开始时间");
        }
    }

    private void copyTemplateFields(SlotTemplateSaveReqVO reqVO, ShopStoreSlotTemplate target) {
        target.setStoreId(reqVO.getStoreId());
        target.setSlotCode(reqVO.getSlotCode().trim());
        target.setSlotName(reqVO.getSlotName().trim());
        target.setStartTime(reqVO.getStartTime());
        target.setEndTime(reqVO.getEndTime());
        target.setDefaultCapacity(reqVO.getDefaultCapacity());
    }

    private boolean matchesDayType(LocalDate date, Integer dayType) {
        if (dayType == null || Objects.equals(dayType, DAY_TYPE_ALL)) {
            return true;
        }
        DayOfWeek dow = date.getDayOfWeek();
        boolean isWeekend = dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY;
        if (Objects.equals(dayType, DAY_TYPE_WEEKEND)) {
            return isWeekend;
        }
        if (Objects.equals(dayType, DAY_TYPE_WEEKDAY)) {
            return !isWeekend;
        }
        return true;
    }

    private ShopStoreSlot buildSlotFromTemplate(Long storeId, LocalDate date, ShopStoreSlotTemplate template) {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setStoreId(storeId);
        slot.setSlotDate(date);
        slot.setSlotCode(template.getSlotCode());
        slot.setSlotName(template.getSlotName());
        slot.setStartTime(template.getStartTime());
        slot.setEndTime(template.getEndTime());
        slot.setTotalCapacity(template.getDefaultCapacity());
        slot.setBookedCount(0);
        slot.setStatus(1);
        Date now = new Date();
        slot.setCreateTime(now);
        slot.setUpdateTime(now);
        return slot;
    }
}
