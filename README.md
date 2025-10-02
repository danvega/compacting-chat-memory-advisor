# Compacting Chat Memory Advisor for Spring AI

A custom Spring AI advisor that intelligently manages conversation history by summarizing older messages instead of 
simply dropping them when memory limits are reached.

## The Problem

Traditional chat memory implementations (like `MessageChatMemoryAdvisor`) use a sliding window approach - 
when the conversation exceeds a certain number of messages, the oldest messages are simply discarded. 
This approach has limitations:

- **Context Loss**: Important information from earlier in the conversation is permanently lost
- **Broken References**: The AI might not remember details it discussed earlier
- **Poor User Experience**: Users have to repeat information they already provided

## The Solution

`CompactingChatMemoryAdvisor` automatically **summarizes** older messages instead of dropping them. 
When your conversation approaches the configured threshold, the advisor:

1. Takes the oldest messages (e.g., the first 40 messages)
2. Uses the LLM to generate a concise summary preserving key information
3. Replaces those messages with a single summary message
4. Keeps recent messages intact for full context

**Result**: Your conversation history stays within limits while retaining important context from the entire conversation.

## Quick Start

### 1. Set Up Your Environment

This example uses OpenAI, but the `CompactingChatMemoryAdvisor` works with **any LLM supported by Spring AI**.
To use a different model (Anthropic Claude, Ollama, Azure OpenAI, etc.), simply replace the
`spring-ai-starter-model-openai` dependency in `pom.xml` with your preferred model starter and update the configuration accordingly.

**For OpenAI:**
```bash
export OPENAI_API_KEY=your-api-key-here
```

### 2. Run the Application

```bash
./mvnw spring-boot:run
```

### 3. Try It Out

**Standard Memory (drops old messages):**
```bash
curl "http://localhost:8080/memory?message=Hello"
```

**Compacting Memory (summarizes old messages):**
```bash
curl "http://localhost:8080/compact/memory?message=Hello"
```

**Manually Trigger Compaction:**
```bash
curl http://localhost:8080/compact/trigger
```

**Clear Conversation History:**
```bash
curl http://localhost:8080/compact/clear
```

## Configuration

Configure compaction behavior in `application.properties`:

```properties
# Maximum messages to retain in memory
compact.memory.max-messages=100

# Trigger compaction when conversation reaches this many messages
compact.memory.compact-threshold=80

# Number of oldest messages to summarize when compacting
compact.memory.messages-to-compact=40
```

### Configuration Guidelines

- **compact-threshold** should be less than **max-messages** (e.g., 80% of max)
- **messages-to-compact** should be less than **compact-threshold**
- Larger values = fewer compaction events but more tokens per summarization
- Smaller values = more frequent compaction but cheaper per event

### Advanced: Using a Different LLM for Summarization

You can use a **different, cheaper/faster LLM** for summarization while keeping your primary model for chat responses.
For example, use OpenAI GPT-5 for chat and Google Gemini 2.5 Flash for summarization to save costs.

**1. Add the Google GenAI dependency to `pom.xml`:**

```xml
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-model-google-genai</artifactId>
</dependency>
```

**2. Configure both models in `application.properties`:**
```properties
# Primary chat model (OpenAI GPT-5)
spring.ai.openai.api-key=${OPENAI_API_KEY}
spring.ai.openai.chat.options.model=gpt-5
spring.ai.openai.chat.options.temperature=1.0

# Summarization model (Gemini 2.5 Flash - cheaper/faster)
spring.ai.google.genai.api-key=${GOOGLE_GENAI_API_KEY}
spring.ai.google.genai.chat.options.model=gemini-2.5-flash
```

**3. Create a separate ChatModel bean for Gemini in `ChatMemoryConfiguration.java`:**
```java
@Bean
@Qualifier("geminiChatModel")
public ChatModel geminiChatModel(GoogleGenAiChatModel googleGenAiChatModel) {
    return googleGenAiChatModel;
}

@Bean
public CompactingChatMemoryAdvisor compactingChatMemoryAdvisor(
        ChatMemory compactingChatMemory,
        @Qualifier("geminiChatModel") ChatModel geminiChatModel,  // Use Gemini for summaries
        CompactingMemoryProperties properties) {
    return new CompactingChatMemoryAdvisor(
            compactingChatMemory,
            geminiChatModel,  // Summaries use cheap/fast Gemini Flash
            properties.maxMessages(),
            properties.compactThreshold(),
            properties.messagesToCompact()
    );
}
```

**Benefits:**
- **Cost savings**: Gemini Flash is significantly cheaper than GPT-5 for summarization tasks
- **Faster summarization**: Flash models are optimized for speed
- **Flexibility**: Mix and match models based on your needs (quality for chat, efficiency for summarization)

## How It Works

### Architecture

```
User Message → CompactingChatMemoryAdvisor
                ├─ Check if compaction needed (message count ≥ threshold?)
                ├─ If yes: Summarize oldest messages via LLM
                ├─ Add message to chat memory
                ├─ Retrieve full conversation history
                └─ Pass to ChatModel for response
```

### Example: Compaction in Action

**Before Compaction (80 messages):**
```
1. User: What's the capital of France?
2. Assistant: The capital of France is Paris.
3. User: Tell me about its history.
4. Assistant: Paris has a rich history dating back to...
...
79. User: What about modern Paris?
80. Assistant: Modern Paris is a global center for...
```

**After Compaction (41 messages):**
```
1. Assistant: [Summary of previous conversation]: Discussion covered French capital Paris,
   its history from Roman times, major landmarks, cultural significance...
41. User: What about modern Paris?
42. Assistant: Modern Paris is a global center for...
```

**Token Savings**: Reduced from ~8,000 tokens to ~4,500 tokens (saving ~3,500 tokens)

## Use Cases

### Customer Support Chatbot
Long conversations with customers can span dozens of messages. Compacting preserves early context (customer details, initial problem) while keeping the conversation within token limits.

### Code Generation Assistant
Multi-turn programming sessions where earlier design decisions matter. Summaries maintain context of architectural choices without bloating the prompt.

### Research Assistant
Extended Q&A sessions where users build on previous questions. Compaction retains thematic continuity without repeating every detail.

## API Endpoints

### `/compact/memory` (GET)
Chat with compacting memory enabled.

**Parameters:**
- `message` (required): Your message to the AI

**Example:**
```bash
curl "http://localhost:8080/compact/memory?message=Tell+me+about+Spring+AI"
```

### `/compact/trigger` (GET)
Manually trigger compaction of conversation history.

**Returns:** Summary of what was compacted (message counts, token savings)

**Example:**
```bash
curl http://localhost:8080/compact/trigger
```

**Response:**
```
Compacted 40 messages into summary. Messages: 80 -> 41, Tokens: 8234 -> 4521 (saved 3713 tokens)
```

### `/compact/clear` (GET)
Clear the conversation history and start fresh.

**Example:**
```bash
curl http://localhost:8080/compact/clear
```

### `/memory` (GET)
Standard chat endpoint using Spring AI's default `MessageChatMemoryAdvisor` (for comparison).

**Example:**
```bash
curl "http://localhost:8080/memory?message=Hello"
```

## Comparison: Standard vs Compacting Memory

| Feature | MessageChatMemoryAdvisor | CompactingChatMemoryAdvisor |
|---------|-------------------------|----------------------------|
| **Approach** | Drop oldest messages | Summarize oldest messages |
| **Context Retention** | Lost after window | Preserved in summary |
| **Token Usage** | Low (fewer messages) | Medium (summary + recent) |
| **Best For** | Short conversations | Long, context-heavy conversations |
| **Complexity** | Simple | Moderate (requires LLM call) |

## Development

### Build
```bash
./mvnw clean install
```

### Run Tests
```bash
./mvnw test
```

### Run Single Test
```bash
./mvnw test -Dtest=CompactingChatMemoryAdvisorTest
```

## Technical Details

- **Spring Boot Version**: 3.5.6
- **Spring AI Version**: 1.0.2
- **Java Version**: 25
- **Token Estimation**: Uses JTokkit for OpenAI token counting
- **Thread Safety**: Uses `InMemoryChatMemory` (thread-safe)

## License

This is a demonstration project for Spring AI custom advisors.

## Contributing

This project demonstrates a custom Spring AI advisor pattern. Feel free to adapt it for your use case.
