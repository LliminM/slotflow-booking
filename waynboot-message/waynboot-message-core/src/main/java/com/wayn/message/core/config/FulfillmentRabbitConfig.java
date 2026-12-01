package com.wayn.message.core.config;

import com.wayn.message.core.constant.MQConstants;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.CustomExchange;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SlotFlow 到店履约异步消息队列配置。
 * 声明履约直连交换机（提醒/候补转正）以及绑定到延迟交换机的爽约超时与临近到店提醒延迟队列。
 */
@Configuration
public class FulfillmentRabbitConfig {

    @Bean
    public DirectExchange fulfillmentDirectExchange() {
        return new DirectExchange(MQConstants.FULFILLMENT_DIRECT_EXCHANGE, true, false);
    }

    @Bean
    public Queue fulfillmentRemindQueue() {
        return new Queue(MQConstants.FULFILLMENT_REMIND_QUEUE, true);
    }

    @Bean
    public Binding fulfillmentRemindBinding() {
        return BindingBuilder.bind(fulfillmentRemindQueue())
                .to(fulfillmentDirectExchange())
                .with(MQConstants.FULFILLMENT_REMIND_ROUTING);
    }

    @Bean
    public Queue fulfillmentWaitlistQueue() {
        return new Queue(MQConstants.FULFILLMENT_WAITLIST_QUEUE, true);
    }

    @Bean
    public Binding fulfillmentWaitlistBinding() {
        return BindingBuilder.bind(fulfillmentWaitlistQueue())
                .to(fulfillmentDirectExchange())
                .with(MQConstants.FULFILLMENT_WAITLIST_ROUTING);
    }

    @Bean
    public Queue fulfillmentNoShowDelayQueue() {
        return new Queue(MQConstants.FULFILLMENT_NOSHOW_DELAY_QUEUE, true);
    }

    @Bean
    public Binding fulfillmentNoShowDelayBinding(@Qualifier("delayExchange") CustomExchange delayExchange) {
        return BindingBuilder.bind(fulfillmentNoShowDelayQueue())
                .to(delayExchange)
                .with(MQConstants.FULFILLMENT_NOSHOW_DELAY_ROUTING)
                .noargs();
    }

    @Bean
    public Queue fulfillmentPreRemindDelayQueue() {
        return new Queue(MQConstants.FULFILLMENT_PRE_REMIND_DELAY_QUEUE, true);
    }

    @Bean
    public Binding fulfillmentPreRemindDelayBinding(@Qualifier("delayExchange") CustomExchange delayExchange) {
        return BindingBuilder.bind(fulfillmentPreRemindDelayQueue())
                .to(delayExchange)
                .with(MQConstants.FULFILLMENT_PRE_REMIND_DELAY_ROUTING)
                .noargs();
    }
}
