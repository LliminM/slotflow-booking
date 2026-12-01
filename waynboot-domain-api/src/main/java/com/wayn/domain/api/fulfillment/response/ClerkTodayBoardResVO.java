package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * 店员/店长当日预约排桌与核销看板视图。
 */
@Data
public class ClerkTodayBoardResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long storeId;

    private String storeName;

    private LocalDate date;

    private int totalCapacity;

    private int bookedCount;

    private int verifiedCount;

    private int pendingCount;

    private int noShowCount;

    private List<SlotBoardItem> slots;

    @Data
    public static class SlotBoardItem implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private Long slotId;
        private String slotName;
        private LocalTime startTime;
        private LocalTime endTime;
        private int totalCapacity;
        private int bookedCount;
        private int verifiedCount;
        private int pendingCount;
        private int noShowCount;
    }
}
