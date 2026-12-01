package com.wayn.data.redis.manager;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 逻辑过期缓存包装对象。
 * 通过在值对象内记录逻辑过期时间戳，支持热点 Key 到期后由单线程异步重建、其余请求直接返回旧值，
 * 在高并发读场景下防止缓存击穿打垮数据库。
 *
 * @param <T> 业务数据类型
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LogicalExpireData<T> implements Serializable {

    private T data;

    private long expireAtMillis;

    public boolean isExpired(long nowMillis) {
        return nowMillis >= expireAtMillis;
    }
}
