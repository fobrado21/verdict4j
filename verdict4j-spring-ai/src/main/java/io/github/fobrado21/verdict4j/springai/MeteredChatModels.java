package io.github.fobrado21.verdict4j.springai;

import io.github.fobrado21.verdict4j.Price;
import java.util.Objects;
import org.aopalliance.aop.Advice;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.aop.ClassFilter;
import org.springframework.aop.MethodMatcher;
import org.springframework.aop.Pointcut;
import org.springframework.aop.framework.AopConfigException;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.framework.autoproxy.AbstractBeanFactoryAwareAdvisingPostProcessor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Measures the model calls of a Spring AI app during verdict4j comparisons: how long each took,
 * its tokens, and with a price its cost, so the summary compares them as it does for a
 * {@code PromptUnderTest}. Outside a comparison the model works as it always does.
 *
 * <p>In a {@code @SpringBootTest}, import it, and every {@link ChatModel} bean is measured, also the
 * one inside an app's own {@code ChatClient}:
 *
 * <pre>
 * &#64;SpringBootTest
 * &#64;Import(MeteredChatModels.class)
 * class ChatbotPromptTest { ... }
 * </pre>
 *
 * <p>A price goes in the test's properties, in dollars per million tokens, as on the provider's
 * pricing page: {@code verdict4j.price.input=0.15} and {@code verdict4j.price.output=0.60}. Without
 * them the summary shows tokens and latency, and no cost.
 *
 * <p>Without Spring wiring, {@link #of(ChatModel)} measures one model. Either way the model keeps
 * its class: it's a subclass proxy, so code that asks for an {@code OllamaChatModel} still gets one.
 *
 * <p>What's measured: every {@code call(Prompt)}, which is how a {@code ChatClient} calls its model.
 * A call through another entry point ({@code call(String)}, a stream) can't be measured yet, so the
 * run it's in reads as "not measured" rather than cheaper than it was. A call made on a thread no
 * run is bound to does the same to the runs going on.
 */
@Configuration(proxyBeanMethods = false)
public class MeteredChatModels {

    /** The property with the price per million input tokens, in dollars. */
    public static final String PRICE_INPUT = "verdict4j.price.input";

    /** The property with the price per million output tokens, in dollars. */
    public static final String PRICE_OUTPUT = "verdict4j.price.output";

    /** Created by Spring when imported. */
    public MeteredChatModels() {}

    /**
     * Measures every {@link ChatModel} bean, priced from {@value #PRICE_INPUT} and
     * {@value #PRICE_OUTPUT} when they're set.
     */
    @Bean
    static BeanPostProcessor verdict4jMeteredChatModels(Environment environment) {
        return new ModelsPostProcessor(price(environment));
    }

    /** Measures {@code model} in comparisons, without a price: tokens and latency, no cost. */
    public static ChatModel of(ChatModel model) {
        return meter(Objects.requireNonNull(model, "model"), null);
    }

    /** Measures {@code model} in comparisons, with its cost at {@code price}. */
    public static ChatModel of(ChatModel model, Price price) {
        return meter(Objects.requireNonNull(model, "model"), Objects.requireNonNull(price, "price"));
    }

    private static ChatModel meter(ChatModel model, Price price) {
        if (Metering.on(model)) {
            return model;
        }
        ProxyFactory factory = new ProxyFactory(model);
        factory.setProxyTargetClass(true);
        factory.addAdvisor(advisor(price));
        try {
            return (ChatModel) factory.getProxy(model.getClass().getClassLoader());
        } catch (AopConfigException e) {
            // A final class can't be subclassed: then it's a ChatModel, measured all the same.
            factory.setProxyTargetClass(false);
            factory.setInterfaces(ChatModel.class);
            return (ChatModel) factory.getProxy(model.getClass().getClassLoader());
        }
    }

    static DefaultPointcutAdvisor advisor(Price price) {
        Advice advice = new Metering(price);
        return new DefaultPointcutAdvisor(new Pointcut() {
            @Override
            public ClassFilter getClassFilter() {
                return ChatModel.class::isAssignableFrom;
            }

            @Override
            public MethodMatcher getMethodMatcher() {
                return MethodMatcher.TRUE;
            }
        }, advice);
    }

    // Both prices or none: a cost from one of them would be wrong.
    static Price price(Environment environment) {
        String input = environment.getProperty(PRICE_INPUT);
        String output = environment.getProperty(PRICE_OUTPUT);
        if (input == null && output == null) {
            return null;
        }
        if (input == null || output == null) {
            throw new IllegalStateException("set both " + PRICE_INPUT + " and " + PRICE_OUTPUT
                    + ", in dollars per million tokens, or neither");
        }
        try {
            return Price.usdPerMillionTokens(Double.parseDouble(input.trim()), Double.parseDouble(output.trim()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(PRICE_INPUT + " and " + PRICE_OUTPUT
                    + " must be dollars per million tokens, such as 0.15 and 0.60; got \"" + input + "\" and \""
                    + output + "\"", e);
        }
    }

    /**
     * Adds the measuring to each {@link ChatModel} bean, as Spring adds its own advice: to an existing
     * proxy, or in a subclass proxy that keeps the bean's class.
     */
    static final class ModelsPostProcessor extends AbstractBeanFactoryAwareAdvisingPostProcessor {

        private static final long serialVersionUID = 1L;

        ModelsPostProcessor(Price price) {
            this.advisor = advisor(price);
            setProxyTargetClass(true);
            setBeforeExistingAdvisors(true);
        }

        @Override
        protected boolean isEligible(Object bean, String beanName) {
            return bean instanceof ChatModel && !Metering.on(bean) && super.isEligible(bean, beanName);
        }
    }
}
