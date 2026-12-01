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

import static com.wayn.data.redis.constant.RedisKeyEnum.FULFILLMENT_NOSHOW_CONSUMER_MAP;

/**
 * 爽约超时延迟队列消费者（预约时段结束 + 宽限时间到期后触发自动爽约流转）。
 */
@Component
public class FulfillmentNoShowDelayConsumer extends AbstractSingleMessageConsumer {

    private final MobileApi mobileApi;

    public FulfillmentNoShowDelayConsumer(MessageConsumerSupport messageConsumerSupport, MobileApi mobileApi) {
        super(messageConsumerSupport);
        this.mobileApi = mobileApi;
    }

    @RabbitListener(queues = MQConstants.FULFILLMENT_NOSHOW_DELAY_QUEUE)
    public void process(Channel channel, Message message) throws IOException {
        consume(channel, message);
    }

    @Override
    protected String consumerName() {
        return "FulfillmentNoShowDelayConsumer";
    }

    @Override
    protected RedisKeyEnum redisKeyEnum() {
        return FULFILLMENT_NOSHOW_CONSUMER_MAP;
    }

    @Override
    protected void handle(String body) throws Exception {
        mobileApi.fulfillmentNoShow(body);
    }
}
