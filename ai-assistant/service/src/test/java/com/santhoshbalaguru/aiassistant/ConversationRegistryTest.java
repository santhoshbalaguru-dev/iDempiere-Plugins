package com.santhoshbalaguru.aiassistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.santhoshbalaguru.aiassistant.chat.ConversationRegistry;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class ConversationRegistryTest {

    @Test
    void evictingAConversationNotifiesTheCallback() {
        var registry = new ConversationRegistry();
        var evicted = new ArrayList<String>();
        registry.onEvict(evicted::add);

        String first = registry.resolve(null, "owner");
        for (int i = 0; i < 10_000; i++) {
            registry.resolve(null, "owner");
        }

        assertThat(evicted).containsExactly(first);
    }
}