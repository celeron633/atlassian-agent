package io.zhile.crack.atlassian.agent;

import org.junit.Test;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * premain 注册流程。
 */
public class AgentPremainTest {

    @Test
    public void premainRegistersKeyTransformer() {
        List<ClassFileTransformer> added = new ArrayList<>();
        Instrumentation inst = (Instrumentation) Proxy.newProxyInstance(
                AgentPremainTest.class.getClassLoader(),
                new Class[]{Instrumentation.class},
                (proxy, method, args) -> {
                    if ("addTransformer".equals(method.getName())) {
                        added.add((ClassFileTransformer) args[0]);
                    }
                    return method.getReturnType().getSimpleName().equals("boolean") ? Boolean.TRUE : null;
                });

        Agent.premain(null, inst);

        assertEquals(1, added.size());
        assertTrue(added.get(0) instanceof KeyTransformer);
    }
}