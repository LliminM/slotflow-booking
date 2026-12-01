package com.wayn.domain.api.fulfillment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ShopStoreSlotMapper extends BaseMapper<ShopStoreSlot> {

    /**
     * 条件扣减时段接待名额（MySQL 行级 CAS 最终防超卖兜底）。
     *
     * @param slotId 时段容量ID
     * @return 更新行数（1=抢占成功，0=名额已满或时段已关停）
     */
    @Update("UPDATE shop_store_slot SET booked_count = booked_count + 1, update_time = NOW() " +
            "WHERE id = #{slotId} AND status = 1 AND booked_count < total_capacity")
    int tryBookSlot(@Param("slotId") Long slotId);

    /**
     * 条件释放时段接待名额（取消预约/爽约释放）。
     *
     * @param slotId 时段容量ID
     * @return 更新行数（1=释放成功，0=无已占名额）
     */
    @Update("UPDATE shop_store_slot SET booked_count = booked_count - 1, update_time = NOW() " +
            "WHERE id = #{slotId} AND booked_count > 0")
    int tryReleaseSlot(@Param("slotId") Long slotId);
}
