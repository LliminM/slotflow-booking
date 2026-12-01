package com.wayn.message.consumer.fulfillment;

import com.rabbitmq.client.Channel;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.message.consumer.client.mobile.MobileApi;
import com.wayn.message.consumer.support.AbstractSingleMessageConsumer;
import com.wayn.message.consumer.support.MessageConsumerSupport;
import com.wayn.message.core.constant.MQConstants;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

import static com.wayn.data.redis.constant.RedisKeyEnum.FULFILLMENT_REMIND_CONSUMER_MAP;

/**
 * 临近到店延迟提醒消费者（开餐前 1 小时触发，消费前强制回查预约当前状态防脏提醒）。
 */
@Component
public class FulfillmentPreRemindDelayConsumer extends AbstractSingleMessageConsumer {

    private final MobileApi mobileApi;

    public FulfillmentPreRemindDelayConsumer(MessageConsumerSupport messageConsumerSupport, MobileApi mobileApi) {
        super(messageConsumerSupport);
        this.mobileApi = mobileApi;
    }

    @RabbitListener(queues = MQConstants.FULFILLMENT_PRE_REMIND_DELAY_QUEUE)
    public void process(Channel channel, Message message) throws IOException {
        consume(channel, message);
    }

    @Override
    protected String consumerName() {
        return "FulfillmentPreRemindDelayConsumer";
    }

    @Override
    protected RedisKeyEnum redisKeyEnum() {
        return FULFILLMENT_REMIND_CONSUMER_MAP;
    }

    @Override
    protected void handle(String body) throws Exception {
        mobileApi.fulfillmentRemind(body);
    }
}
