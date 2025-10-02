package dev.danvega.compact.advisor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.*;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CompactingChatMemoryAdvisorTest {

    @Mock
    private ChatModel chatModel;

    @Mock
    private CallAdvisorChain chain;

    @Mock
    private ChatResponse chatResponse;

    @Mock
    private Generation generation;

    @Mock
    private AssistantMessage assistantMessage;

    private ChatMemory chatMemory;
    private CompactingChatMemoryAdvisor advisor;

    @BeforeEach
    void setUp() {
        chatMemory = new SimpleChatMemory();
        advisor = new CompactingChatMemoryAdvisor(
                chatMemory,
                chatModel,
                10,  // maxMessages
                6,   // compactThreshold
                4    // messagesToCompact
        );
    }

    /**
     * Simple in-memory implementation of ChatMemory for testing
     */
    static class SimpleChatMemory implements ChatMemory {
        private final Map<String, List<Message>> conversations = new ConcurrentHashMap<>();

        @Override
        public void add(String conversationId, Message message) {
            conversations.computeIfAbsent(conversationId, k -> new ArrayList<>()).add(message);
        }

        @Override
        public void add(String conversationId, List<Message> messages) {
            conversations.computeIfAbsent(conversationId, k -> new ArrayList<>()).addAll(messages);
        }

        @Override
        public List<Message> get(String conversationId) {
            return new ArrayList<>(conversations.getOrDefault(conversationId, new ArrayList<>()));
        }

        @Override
        public void clear(String conversationId) {
            conversations.remove(conversationId);
        }
    }

    @Nested
    @DisplayName("Compaction Threshold Tests")
    class CompactionThresholdTests {

        @Test
        @DisplayName("Should NOT compact when below threshold")
        void shouldNotCompactBelowThreshold() {
            // Given: 5 messages (below threshold of 6)
            String conversationId = "test-conversation";
            chatMemory.add(conversationId, new UserMessage("Message 1"));
            chatMemory.add(conversationId, new AssistantMessage("Response 1"));
            chatMemory.add(conversationId, new UserMessage("Message 2"));
            chatMemory.add(conversationId, new AssistantMessage("Response 2"));
            chatMemory.add(conversationId, new UserMessage("Message 3"));

            // Mock the chain response
            when(chain.nextCall(any())).thenReturn(mockResponse("Response 3"));

            // When: Processing a new request
            ChatClientRequest request = createRequest("Message 4", conversationId);
            advisor.adviseCall(request, chain);

            // Then: No summarization should occur (chatModel should not be called for summary)
            verify(chatModel, never()).call(any(Prompt.class));

            // And: All original messages should still be present
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages).hasSize(7); // 5 original + new user message + new assistant message
        }

        @Test
        @DisplayName("Should compact when threshold is reached")
        void shouldCompactWhenThresholdReached() {
            // Given: 6 messages (at threshold)
            String conversationId = "test-conversation";
            chatMemory.add(conversationId, new UserMessage("Message 1"));
            chatMemory.add(conversationId, new AssistantMessage("Response 1"));
            chatMemory.add(conversationId, new UserMessage("Message 2"));
            chatMemory.add(conversationId, new AssistantMessage("Response 2"));
            chatMemory.add(conversationId, new UserMessage("Message 3"));
            chatMemory.add(conversationId, new AssistantMessage("Response 3"));

            // Mock summarization response
            ChatResponse summaryResponse = mockChatResponse("Summary of conversation");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);
            when(chain.nextCall(any())).thenReturn(mockResponse("Response 4"));

            // When: Processing a new request
            ChatClientRequest request = createRequest("Message 4", conversationId);
            advisor.adviseCall(request, chain);

            // Then: Summarization should occur
            verify(chatModel, times(1)).call(any(Prompt.class));

            // And: Messages should be compacted
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages).hasSize(5); // summary + 2 remaining + new user message + new assistant message
            assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
            assertThat(messages.get(0).getText()).contains("Summary of previous conversation:");
        }

        @Test
        @DisplayName("Should compact when above threshold")
        void shouldCompactWhenAboveThreshold() {
            // Given: 8 messages (above threshold)
            String conversationId = "test-conversation";
            for (int i = 1; i <= 4; i++) {
                chatMemory.add(conversationId, new UserMessage("Message " + i));
                chatMemory.add(conversationId, new AssistantMessage("Response " + i));
            }

            // Mock summarization response
            ChatResponse summaryResponse = mockChatResponse("Summary of conversation");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);
            when(chain.nextCall(any())).thenReturn(mockResponse("Response 5"));

            // When: Processing a new request
            ChatClientRequest request = createRequest("Message 5", conversationId);
            advisor.adviseCall(request, chain);

            // Then: Summarization should occur
            verify(chatModel, times(1)).call(any(Prompt.class));
        }
    }

    @Nested
    @DisplayName("Manual Compaction Tests")
    class ManualCompactionTests {

        @Test
        @DisplayName("Should compact using default conversation ID")
        void shouldCompactUsingDefaultConversationId() {
            // Given: Messages in default conversation
            for (int i = 1; i <= 5; i++) {
                chatMemory.add("default", new UserMessage("Message " + i));
                chatMemory.add("default", new AssistantMessage("Response " + i));
            }

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary of conversation");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);

            // When: Manual compaction
            String result = advisor.compact();

            // Then: Should compact successfully
            assertThat(result).contains("Compacted 4 messages");
            List<Message> messages = chatMemory.get("default");
            assertThat(messages).hasSize(7); // summary + 6 remaining messages
        }

        @Test
        @DisplayName("Should compact using specified conversation ID")
        void shouldCompactUsingSpecifiedConversationId() {
            // Given: Messages in specific conversation
            String conversationId = "custom-conversation";
            for (int i = 1; i <= 5; i++) {
                chatMemory.add(conversationId, new UserMessage("Message " + i));
                chatMemory.add(conversationId, new AssistantMessage("Response " + i));
            }

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary of conversation");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);

            // When: Manual compaction
            String result = advisor.compact(conversationId);

            // Then: Should compact successfully
            assertThat(result).contains("Compacted 4 messages");
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages).hasSize(7); // summary + 6 remaining messages
        }

        @Test
        @DisplayName("Should return message when not enough messages to compact")
        void shouldReturnMessageWhenNotEnoughMessages() {
            // Given: Only 3 messages (below messagesToCompact of 4)
            String conversationId = "test-conversation";
            chatMemory.add(conversationId, new UserMessage("Message 1"));
            chatMemory.add(conversationId, new AssistantMessage("Response 1"));
            chatMemory.add(conversationId, new UserMessage("Message 2"));

            // When: Manual compaction
            String result = advisor.compact(conversationId);

            // Then: Should return not enough messages
            assertThat(result).contains("Not enough messages to compact");
            assertThat(result).contains("Current: 3");
            assertThat(result).contains("minimum: 4");

            // And: No summarization should occur
            verify(chatModel, never()).call(any(Prompt.class));
        }
    }

    @Nested
    @DisplayName("Message Handling Tests")
    class MessageHandlingTests {

        @Test
        @DisplayName("Should preserve message order after compaction")
        void shouldPreserveMessageOrderAfterCompaction() {
            // Given: 6 messages with identifiable content
            String conversationId = "test-conversation";
            chatMemory.add(conversationId, new UserMessage("Old 1"));
            chatMemory.add(conversationId, new AssistantMessage("Old Response 1"));
            chatMemory.add(conversationId, new UserMessage("Old 2"));
            chatMemory.add(conversationId, new AssistantMessage("Old Response 2"));
            chatMemory.add(conversationId, new UserMessage("Keep 1"));
            chatMemory.add(conversationId, new AssistantMessage("Keep Response 1"));

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);
            when(chain.nextCall(any())).thenReturn(mockResponse("New Response"));

            // When: Processing new request to trigger compaction
            ChatClientRequest request = createRequest("New Message", conversationId);
            advisor.adviseCall(request, chain);

            // Then: Order should be: summary, kept messages, new messages
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
            assertThat(messages.get(0).getText()).contains("Summary of previous conversation:");
            assertThat(((UserMessage) messages.get(1)).getText()).isEqualTo("Keep 1");
            assertThat(messages.get(2).getText()).isEqualTo("Keep Response 1");
            assertThat(((UserMessage) messages.get(3)).getText()).isEqualTo("New Message");
            assertThat(messages.get(4).getText()).isEqualTo("New Response");
        }

        @Test
        @DisplayName("Should format summary message correctly")
        void shouldFormatSummaryMessageCorrectly() {
            // Given: Messages to compact
            String conversationId = "test-conversation";
            for (int i = 1; i <= 4; i++) {
                chatMemory.add(conversationId, new UserMessage("Message " + i));
                chatMemory.add(conversationId, new AssistantMessage("Response " + i));
            }

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Concise summary of the conversation");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);

            // When: Manual compaction
            advisor.compact(conversationId);

            // Then: Summary should have correct format
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
            assertThat(messages.get(0).getText())
                    .startsWith("Summary of previous conversation: ")
                    .contains("Concise summary of the conversation");
        }

        @Test
        @DisplayName("Should handle user and assistant messages in conversation text")
        void shouldHandleUserAndAssistantMessagesInConversationText() {
            // Given: Messages to compact
            String conversationId = "test-conversation";
            chatMemory.add(conversationId, new UserMessage("User question"));
            chatMemory.add(conversationId, new AssistantMessage("Assistant answer"));
            chatMemory.add(conversationId, new UserMessage("Follow-up question"));
            chatMemory.add(conversationId, new AssistantMessage("Follow-up answer"));

            // Capture the summarization prompt
            ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
            ChatResponse summaryResponse = mockChatResponse("Summary");
            when(chatModel.call(promptCaptor.capture())).thenReturn(summaryResponse);

            // When: Manual compaction
            advisor.compact(conversationId);

            // Then: Conversation text should contain role labels
            String capturedPrompt = promptCaptor.getValue().getInstructions().get(0).getText();
            assertThat(capturedPrompt)
                    .contains("User: User question")
                    .contains("Assistant: Assistant answer")
                    .contains("User: Follow-up question")
                    .contains("Assistant: Follow-up answer");
        }
    }

    @Nested
    @DisplayName("Multi-Conversation Tests")
    class MultiConversationTests {

        @Test
        @DisplayName("Should handle multiple conversations independently")
        void shouldHandleMultipleConversationsIndependently() {
            // Given: Two separate conversations
            String conv1 = "conversation-1";
            String conv2 = "conversation-2";

            chatMemory.add(conv1, new UserMessage("Conv1 Msg1"));
            chatMemory.add(conv1, new AssistantMessage("Conv1 Resp1"));

            chatMemory.add(conv2, new UserMessage("Conv2 Msg1"));
            chatMemory.add(conv2, new AssistantMessage("Conv2 Resp1"));

            // When: Retrieving messages
            List<Message> messages1 = chatMemory.get(conv1);
            List<Message> messages2 = chatMemory.get(conv2);

            // Then: Conversations should be independent
            assertThat(messages1).hasSize(2);
            assertThat(messages2).hasSize(2);
            assertThat(((UserMessage) messages1.get(0)).getText()).isEqualTo("Conv1 Msg1");
            assertThat(((UserMessage) messages2.get(0)).getText()).isEqualTo("Conv2 Msg1");
        }

        @Test
        @DisplayName("Should compact one conversation without affecting others")
        void shouldCompactOneConversationWithoutAffectingOthers() {
            // Given: Two conversations, one at threshold
            String conv1 = "conversation-1";
            String conv2 = "conversation-2";

            // Conv1: 6 messages (at threshold)
            for (int i = 1; i <= 3; i++) {
                chatMemory.add(conv1, new UserMessage("Conv1 Msg " + i));
                chatMemory.add(conv1, new AssistantMessage("Conv1 Resp " + i));
            }

            // Conv2: 2 messages (below threshold)
            chatMemory.add(conv2, new UserMessage("Conv2 Msg1"));
            chatMemory.add(conv2, new AssistantMessage("Conv2 Resp1"));

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);
            when(chain.nextCall(any())).thenReturn(mockResponse("New Response"));

            // When: Processing conv1 to trigger compaction
            ChatClientRequest request = createRequest("Conv1 Msg4", conv1);
            advisor.adviseCall(request, chain);

            // Then: Conv1 should be compacted
            List<Message> messages1 = chatMemory.get(conv1);
            assertThat(messages1.get(0)).isInstanceOf(SystemMessage.class);
            assertThat(messages1.get(0).getText()).contains("Summary of previous conversation:");

            // And: Conv2 should be unchanged
            List<Message> messages2 = chatMemory.get(conv2);
            assertThat(messages2).hasSize(2);
            assertThat(messages2.get(0).getText()).doesNotContain("Summary");
        }

        @Test
        @DisplayName("Should extract conversation ID from request context")
        void shouldExtractConversationIdFromRequestContext() {
            // Given: Request with custom conversation ID in context
            String customId = "custom-conv-id";
            ChatClientRequest request = createRequest("Test message", customId);

            when(chain.nextCall(any())).thenReturn(mockResponse("Response"));

            // When: Processing request
            advisor.adviseCall(request, chain);

            // Then: Message should be in the custom conversation
            List<Message> messages = chatMemory.get(customId);
            assertThat(messages).hasSize(2); // user + assistant
            assertThat(((UserMessage) messages.get(0)).getText()).isEqualTo("Test message");
        }
    }

    @Nested
    @DisplayName("Edge Case Tests")
    class EdgeCaseTests {

        @Test
        @DisplayName("Should handle empty conversation history")
        void shouldHandleEmptyConversationHistory() {
            // Given: Empty conversation
            String conversationId = "empty-conversation";
            when(chain.nextCall(any())).thenReturn(mockResponse("First response"));

            // When: Processing first message
            ChatClientRequest request = createRequest("First message", conversationId);
            advisor.adviseCall(request, chain);

            // Then: Should add messages successfully
            List<Message> messages = chatMemory.get(conversationId);
            assertThat(messages).hasSize(2);
        }

        @Test
        @DisplayName("Should handle single message in conversation")
        void shouldHandleSingleMessageInConversation() {
            // Given: One message in conversation
            String conversationId = "single-message";
            chatMemory.add(conversationId, new UserMessage("Only message"));

            // When: Attempting manual compaction
            String result = advisor.compact(conversationId);

            // Then: Should not compact
            assertThat(result).contains("Not enough messages to compact");
            verify(chatModel, never()).call(any(Prompt.class));
        }

        @Test
        @DisplayName("Should use default conversation ID when not specified")
        void shouldUseDefaultConversationIdWhenNotSpecified() {
            // Given: Request without conversation ID in context
            ChatClientRequest request = ChatClientRequest.builder()
                    .prompt(new Prompt(List.of(new UserMessage("Test message"))))
                    .context(Map.of())
                    .build();

            when(chain.nextCall(any())).thenReturn(mockResponse("Response"));

            // When: Processing request
            advisor.adviseCall(request, chain);

            // Then: Should use default conversation ID
            List<Message> messages = chatMemory.get("default");
            assertThat(messages).hasSize(2);
        }

        @Test
        @DisplayName("Should handle exactly at threshold boundary")
        void shouldHandleExactlyAtThresholdBoundary() {
            // Given: Exactly 6 messages (threshold)
            String conversationId = "boundary-test";
            chatMemory.add(conversationId, new UserMessage("Msg1"));
            chatMemory.add(conversationId, new AssistantMessage("Resp1"));
            chatMemory.add(conversationId, new UserMessage("Msg2"));
            chatMemory.add(conversationId, new AssistantMessage("Resp2"));
            chatMemory.add(conversationId, new UserMessage("Msg3"));
            chatMemory.add(conversationId, new AssistantMessage("Resp3"));

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);
            when(chain.nextCall(any())).thenReturn(mockResponse("Resp4"));

            // When: Processing new message
            ChatClientRequest request = createRequest("Msg4", conversationId);
            advisor.adviseCall(request, chain);

            // Then: Should compact
            verify(chatModel, times(1)).call(any(Prompt.class));
        }
    }

    @Nested
    @DisplayName("Token Count Tests")
    class TokenCountTests {

        @Test
        @DisplayName("Should report token savings in compaction result")
        void shouldReportTokenSavingsInCompactionResult() {
            // Given: Messages to compact
            String conversationId = "token-test";
            for (int i = 1; i <= 5; i++) {
                chatMemory.add(conversationId, new UserMessage("This is a longer message to test token counting " + i));
                chatMemory.add(conversationId, new AssistantMessage("This is a longer response to test token counting " + i));
            }

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Brief summary");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);

            // When: Manual compaction
            String result = advisor.compact(conversationId);

            // Then: Should report token information
            assertThat(result).contains("Tokens:");
            assertThat(result).contains("->");
            assertThat(result).contains("saved");
        }

        @Test
        @DisplayName("Should report message count changes in compaction result")
        void shouldReportMessageCountChangesInCompactionResult() {
            // Given: Messages to compact
            String conversationId = "message-count-test";
            for (int i = 1; i <= 5; i++) {
                chatMemory.add(conversationId, new UserMessage("Message " + i));
                chatMemory.add(conversationId, new AssistantMessage("Response " + i));
            }

            // Mock summarization
            ChatResponse summaryResponse = mockChatResponse("Summary");
            when(chatModel.call(any(Prompt.class))).thenReturn(summaryResponse);

            // When: Manual compaction
            String result = advisor.compact(conversationId);

            // Then: Should report message count changes
            assertThat(result).contains("Messages: 10 -> 7");
            assertThat(result).contains("Compacted 4 messages");
        }
    }

    // Helper methods

    private ChatClientRequest createRequest(String userMessage, String conversationId) {
        return ChatClientRequest.builder()
                .prompt(new Prompt(List.of(new UserMessage(userMessage))))
                .context(Map.of(ChatMemory.CONVERSATION_ID, conversationId))
                .build();
    }

    private ChatClientResponse mockResponse(String content) {
        ChatResponse chatResponse = mockChatResponse(content);
        return ChatClientResponse.builder()
                .chatResponse(chatResponse)
                .build();
    }

    private ChatResponse mockChatResponse(String content) {
        AssistantMessage message = new AssistantMessage(content);
        Generation generation = new Generation(message);
        return new ChatResponse(List.of(generation));
    }
}
