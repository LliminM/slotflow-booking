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

import static com.wayn.data.redis.constant.RedisKeyEnum.FULFILLMENT_WAITLIST_CONSUMER_MAP;

/**
 * 约满候补队列自动顺延转正消费者（名额取消释放或商家临时加号后触发）。
 */
@Component
public class FulfillmentWaitlistPromoteConsumer extends AbstractSingleMessageConsumer {

    private final MobileApi mobileApi;

    public FulfillmentWaitlistPromoteConsumer(MessageConsumerSupport messageConsumerSupport, MobileApi mobileApi) {
        super(messageConsumerSupport);
        this.mobileApi = mobileApi;
    }

    @RabbitListener(queues = MQConstants.FULFILLMENT_WAITLIST_QUEUE)
    public void process(Channel channel, Message message) throws IOException {
        consume(channel, message);
    }

    @Override
    protected String consumerName() {
        return "FulfillmentWaitlistPromoteConsumer";
    }

    @Override
    protected RedisKeyEnum redisKeyEnum() {
        return FULFILLMENT_WAITLIST_CONSUMER_MAP;
    }

    @Override
    protected void handle(String body) throws Exception {
        mobileApi.fulfillmentWaitlistPromote(body);
    }
}
