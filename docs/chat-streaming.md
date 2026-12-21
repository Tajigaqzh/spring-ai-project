# AI 对话中的 WebSocket、SSE 和 HTTP Streaming

如果要给本项目做一个能逐字显示回答的网页，**先用现有的 POST + SSE 接口**。如果只想显示一段连续的文字，纯文本流更简单。如果要求在同一条连接上随时发送新指令、确认操作和接收通知，再考虑 WebSocket。

**SSE 是 HTTP Streaming 的一种标准格式。** 下文把 HTTP Streaming 这一列限定为纯文本流，方便比较。HTTP 也可以传 NDJSON 等其他格式。

| 对比项 | HTTP Streaming 纯文本 | SSE | WebSocket |
| --- | --- | --- | --- |
| 通信方式 | 一次请求，响应分段到达 | 一次请求，响应包含多个事件 | 建立连接后双方均可主动发消息 |
| 消息边界 | 只有连续字节，由应用解释 | 空行结束一个事件 | 浏览器按完整消息触发 message |
| 浏览器 API | fetch + ReadableStream | GET 可用 EventSource，POST 用 fetch 配合解析器 | WebSocket |
| 表示结束 | HTTP 响应流结束 | 本项目发送 done 并结束响应 | 自定义 done，连接可继续使用 |
| 停止生成 | 取消请求 | 取消请求或单独发送停止请求 | 可自定义 cancel 消息 |
| 断线恢复 | 应用实现 | EventSource 支持重连，补发需服务端支持 | 应用实现重连和补发 |
| 适合 | 纯文字、日志 | 文本、进度、引用和工具事件 | 持续双向交互、多人协作 |

## 示例使用方式

后端使用 Java 21、Spring WebFlux 和项目已有的 [ChatService](../src/main/java/com/hp/springaiproject/service/ChatService.java)。三个示例都让用户提问，浏览器边接收边展示。**只有 SSE 已经在项目里运行**。纯文本和 WebSocket 是可选的示例代码，需按各节说明加入后端才能访问。

前端使用原生 JavaScript。把下面的 HTML 保存为同源页面，例如开发时放在 `src/main/resources/static/demo.html`，启动应用后访问 `http://127.0.0.1:8080/demo.html`。每次将一节的前端代码放入脚本标签中。示例直接使用文本节点显示输出，避免把模型生成的 HTML 当成网页执行。

```html
<!doctype html>
<html lang="zh-CN">
<meta charset="utf-8">
<title>流式问答</title>
<form>
  <input id="question" required value="请用三句话介绍 Spring AI">
  <button id="send">发送</button>
  <button id="stop" type="button" disabled>停止</button>
</form>
<pre id="answer" style="white-space:pre-wrap"></pre>
<script type="module">
  const form = document.querySelector("form");
  const input = document.querySelector("#question");
  const send = document.querySelector("#send");
  const stop = document.querySelector("#stop");
  const answer = document.querySelector("#answer");
  function busy(value) {
    send.disabled = value;
    stop.disabled = !value;
  }
  // HTTP 纯文本与 SSE 共用。每次提交对应一个独立的 HTTP 请求。
  function bindHttp(run) {
    form.onsubmit = async e => {
      e.preventDefault();
      if (send.disabled || !input.value.trim()) return;
      const controller = new AbortController();
      stop.onclick = () => controller.abort();
      answer.textContent = "";
      busy(true);
      try {
        await run(input.value.trim(), controller.signal);
      } catch (err) {
        answer.append(err.name === "AbortError" ? "\n已停止" : "\n请求失败：" + err.message);
      } finally {
        busy(false);
      }
    };
  }
  // 在这里粘贴下文任意一节的前端代码
</script>
</html>
```

## 1. HTTP Streaming 纯文本流

### 原理

浏览器发送 POST，服务端收到模型片段就向同一个响应体写入 UTF-8 字节。浏览器可以在响应结束前读取字节。HTTP/1.1 常用分块传输，HTTP/2 使用 DATA 帧。应用无需手写分块编码。

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant S as WebFlux
    B->>S: POST /api/chat/text
    S-->>B: 200 text/plain
    S-->>B: 你好
    S-->>B: 世界
    S-->>B: 响应结束
```

### 后端

在 [ChatController](../src/main/java/com/hp/springaiproject/controller/ChatController.java) 中增加以下方法。复用已有的 ChatRequest 和 chatService，取出 message 文本，单独通过响应头传回会话 ID。使用 writeAndFlushWith 在每段写入后请求刷新，代理或浏览器仍可能合并片段。

```java
@PostMapping(value = "/text", produces = MediaType.TEXT_PLAIN_VALUE)
public reactor.core.publisher.Mono<Void> text(
        @RequestBody ChatRequest request,
        org.springframework.http.server.reactive.ServerHttpResponse response) {
    if (request.question() == null || request.question().isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "问题不能为空");
    }
    UUID id = request.conversationId() == null ? UUID.randomUUID() : request.conversationId();
    response.getHeaders().set("X-Conversation-Id", id.toString());
    response.getHeaders().set("Content-Type", "text/plain;charset=UTF-8");
    var chunks = chatService.stream(id, request.question()).mapNotNull(event -> {
        if ("error".equals(event.event())) {
            throw new IllegalStateException("生成失败");
        }
        return "message".equals(event.event()) ? event.data() : null;
    });
    return response.writeAndFlushWith(chunks.map(text ->
            reactor.core.publisher.Mono.just(response.bufferFactory()
                    .wrap(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
}
```

### 前端

```js
let conversationId;
bindHttp(async (question, signal) => {
  const res = await fetch("/api/chat/text", {
    method: "POST", signal,
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify({question, conversationId})
  });
  if (!res.ok || !res.body) throw new Error("HTTP " + res.status);
  conversationId = res.headers.get("X-Conversation-Id");
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  while (true) {
    const {value, done} = await reader.read();
    if (done) break;
    answer.append(value);
  }
});
```

**优点**是代码少，收到的文本可以直接展示。**缺点**是缺少事件类型，难以区分回答、工具进度和业务错误。网络的一次读取可能只收到半个汉字，也可能收到多段模型输出。TextDecoderStream 可以处理跨分片的 UTF-8 字符。使用 `await res.text()` 会等到整段响应结束。

## 2. SSE 服务器发送事件

### 原理

SSE 通过 HTTP 发送 UTF-8 文本，响应的 Content-Type 是 `text/event-stream`。每个事件可以有 event、data、id 和 retry 字段，以空行分隔。多行 data 会用换行符拼接。以下是本项目的响应示例。

```text
event:session
data: 23ca42cd-3b72-48ad-95a6-d36815f3f5d0

event:message
data: 你好

event:message
data: 世界

event:done
data: [DONE]

```

这里 session、message、done 和 error 是应用定义的事件名。会话 UUID 用于查询 Redis 历史，和 SSE 的事件序号 id 用途不同。

### 后端

以下是现有 Controller 的核心写法。consumes 约束请求体类型，可以省略。produces 声明 SSE 响应。Service 使用 Flux 逐段产生事件，由 WebFlux 订阅并编码，控制器无需手动调用 subscribe 或 blockLast。

```java
@PostMapping(value = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public Flux<ServerSentEvent<String>> stream(@RequestBody ChatRequest request) {
    if (request.question() == null || request.question().isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "问题不能为空");
    }
    return chatService.stream(request.conversationId(), request.question().strip());
}
```

### 前端

浏览器原生 EventSource 使用 GET，无法直接给本项目的 POST 接口发送 JSON。下面用 fetch 配合 eventsource-parser 解析事件。示例从 CDN 加载模块，正式项目可通过 npm 安装并锁定依赖。不要把每次 read 的结果直接按空行切开，单个事件可能跨多次读取。

```js
import {createParser} from "https://esm.sh/eventsource-parser@3";

let conversationId;
bindHttp(async (question, signal) => {
  const res = await fetch("/api/chat/stream", {
    method: "POST", signal,
    headers: {"Content-Type": "application/json", "Accept": "text/event-stream"},
    body: JSON.stringify({question, conversationId})
  });
  if (!res.ok || !res.body) throw new Error("HTTP " + res.status);
  let finished = false;
  const parser = createParser({
    onEvent({event, data}) {
      if (event === "session") conversationId = data;
      if (event === "message") answer.append(data);
      if (event === "done") finished = true;
      if (event === "error") throw new Error(data);
    }
  });
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  try {
    while (true) {
      const {value, done} = await reader.read();
      if (done) break;
      parser.feed(value);
    }
    if (!finished) throw new Error("连接提前关闭");
  } finally {
    await reader.cancel().catch(() => {});
  }
});
```

**优点**是回答、状态、错误可以分开处理，普通 HTTP 网关也能转发。**缺点**是响应流只有服务端向浏览器发送数据。若用户要在生成中途确认工具操作，可另发 POST 携带任务 ID 和决定。fetch 不会自动重连。直接重发原问题可能重复计费或执行工具，恢复前要设计请求去重与事件补发。

## 3. WebSocket 双向消息

### 原理

客户端与服务器握手建立连接，随后双方都可以主动发送文本或二进制消息。下面约定一个连接对应一个会话，一次只生成一条回答。客户端直接发送问题文本，服务端发送 JSON 消息。回答结束发 done，连接继续保留。

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant W as WebSocket 服务
    B->>W: 建立 /ws/chat 连接
    B->>W: 第一个问题
    W-->>B: message 片段
    W-->>B: done
    B->>W: 追问
    W-->>B: message 片段
    W-->>B: done
    B->>W: 关闭连接
```

### 后端

在项目的 config 包下新增 ChatSocketConfig 即可试用。使用 WebFlux 的 WebSocketHandler，复用 ChatService 的事件，并将其转换为 JSON。concatMap 保证同一连接的提问顺序。示例只允许来自本机示例页面的浏览器连接。

```java
package com.hp.springaiproject.config;

import com.hp.springaiproject.service.ChatService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping;
import org.springframework.web.reactive.socket.CloseStatus;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.adapter.WebSocketHandlerAdapter;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

@Configuration
public class ChatSocketConfig {
    @Bean
    WebSocketHandlerAdapter chatSocketAdapter() {
        return new WebSocketHandlerAdapter();
    }

    @Bean
    SimpleUrlHandlerMapping chatSocketMapping(ChatService chat) {
        var json = JsonMapper.builder().build();
        WebSocketHandler handler = socket -> {
            String origin = socket.getHandshakeInfo().getHeaders().getOrigin();
            if (!"http://127.0.0.1:8080".equals(origin)) {
                return socket.close(CloseStatus.POLICY_VIOLATION);
            }
            UUID id = UUID.randomUUID();
            var replies = socket.receive()
                    .map(frame -> frame.getPayloadAsText().strip())
                    .filter(question -> !question.isEmpty())
                    .concatMap(question -> chat.stream(id, question))
                    .map(event -> json.writeValueAsString(
                            Map.of("type", event.event(), "data", event.data())))
                    .map(socket::textMessage);
            return socket.send(replies);
        };
        return new SimpleUrlHandlerMapping(Map.of("/ws/chat", handler), -1);
    }
}
```

### 前端

```js
const protocol = location.protocol === "https:" ? "wss:" : "ws:";
let socket;
form.onsubmit = e => {
  e.preventDefault();
  const question = input.value.trim();
  if (!question || send.disabled) return;
  busy(true);
  answer.textContent = "";
  if (socket?.readyState === WebSocket.OPEN) {
    socket.send(question);
    return;
  }
  socket = new WebSocket(protocol + "//" + location.host + "/ws/chat");
  socket.onopen = () => socket.send(question);
  socket.onmessage = e => {
    const {type, data} = JSON.parse(e.data);
    if (type === "message") answer.append(data);
    if (type === "error") answer.append("\n" + data);
    if (type === "done" || type === "error") busy(false);
  };
  socket.onclose = () => {
    if (send.disabled) answer.append("\n连接已关闭");
    busy(false);
  };
};
stop.onclick = () => socket?.close();
```

**优点**是同一连接可反复交互，适合实时指令、通知和任务确认。**缺点**是要设计消息协议、鉴权、心跳、重连、流量控制和跨实例路由。上面的停止按钮关闭连接，下次连接会生成新 UUID。关闭连接不能保证上游立即停止计费或撤销已执行的操作。若要保持会话并精确取消某次生成，应为请求分配 requestId，把 cancel 消息交给独立的控制逻辑，避免排在正在生成的回答后面。

## 4. 断线重连与续传：纯文本和 SSE

假设模型已经生成了“你好世界”，浏览器只显示了“你好”就断线。重新提交问题可能再调用一次模型，得到不同回答。下面让浏览器**重新订阅同一次生成**，只补发“世界”。

| 标识 | 作用 | 何时变化 |
| --- | --- | --- |
| conversationId | 标识多轮会话 | 新建对话时更换 |
| requestId | 标识这一轮生成 | 每次新提问生成，断线重试时保持不变 |
| offset | 纯文本已展示的 UTF-8 字节数 | 展示“你好”后为 6 |
| Last-Event-ID | SSE 最后处理完的事件序号 | 每完整处理一个事件后更新 |

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant S as WebFlux 回放缓存
    participant M as 模型
    B->>S: POST 创建或订阅同一 requestId
    S->>M: 首次订阅才开始生成
    M-->>S: 你好
    S-->>B: 你好
    Note over B,S: 网络中断，模型继续生成
    M-->>S: 世界
    B->>S: 相同 requestId 和已处理位置
    S-->>B: 补发世界，继续推送后续内容
```

### 后端：两个可续传的接口

以下是独立的教学示例。将整个类放到 controller 包，使用新的路径，不需要替换已有接口。浏览器第一次发送问题和两个 UUID。收到响应头后，重连只发送两个 UUID。缓存过期返回 410，避免把续传误当成新提问。若首个响应头都没收到，浏览器会携带原问题和相同 requestId 重试。

`Flux.cache()` 让首次订阅启动生成，客户端断开后仍保留上游订阅。后续订阅先重放历史，再接收实时内容。这里缓存的是一轮生成的事件，和 Redis 中用于多轮问答的会话记忆分开。

```java
package com.hp.springaiproject.controller;

import com.hp.springaiproject.service.ChatService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/chat/resume")
public class ResumeChatController {
    private final ChatService chat;
    private final ConcurrentHashMap<UUID, Turn> turns = new ConcurrentHashMap<>();

    public ResumeChatController(ChatService chat) {
        this.chat = chat;
    }

    public record Request(UUID conversationId, UUID requestId, String question) {}
    private record Turn(UUID conversationId, String question,
                        Flux<ServerSentEvent<String>> events) {}

    private Flux<ServerSentEvent<String>> events(Request req) {
        if (req.requestId() == null || req.conversationId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Turn turn = turns.computeIfAbsent(req.requestId(), key -> {
            if (req.question() == null) {
                throw new ResponseStatusException(HttpStatus.GONE, "本轮缓存已失效");
            }
            if (req.question().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            var replay = chat.stream(req.conversationId(), req.question())
                    .timeout(Duration.ofSeconds(90))
                    .onErrorResume(ex -> Flux.just(ServerSentEvent.builder("生成中断")
                            .event("error").build()))
                    // 在 cache 前安排清理，避免单个浏览器断开时提前删除。
                    .doFinally(signal -> Schedulers.parallel().schedule(
                            () -> turns.remove(key), 5, TimeUnit.MINUTES))
                    .cache();
            return new Turn(req.conversationId(), req.question(), replay);
        });
        if (!turn.conversationId().equals(req.conversationId())
                || (req.question() != null && !turn.question().equals(req.question()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请求 ID 已被占用");
        }
        return turn.events();
    }

    @PostMapping(value = "/text", produces = MediaType.TEXT_PLAIN_VALUE)
    public Mono<Void> text(@RequestBody Request req,
                           @RequestParam(defaultValue = "0") long offset,
                           ServerHttpResponse response) {
        if (offset < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        response.getHeaders().set("Content-Type", "text/plain;charset=UTF-8");
        response.getHeaders().setCacheControl("no-store");
        AtomicLong remaining = new AtomicLong(offset);
        Flux<DataBuffer> body = events(req).handle((event, sink) -> {
            if ("error".equals(event.event())) {
                sink.error(new IllegalStateException("生成失败"));
            } else if ("message".equals(event.event()) && event.data() != null) {
                byte[] bytes = event.data().getBytes(StandardCharsets.UTF_8);
                int skip = (int) Math.min(remaining.get(), bytes.length);
                remaining.addAndGet(-skip);
                if (skip < bytes.length) {
                    var buffer = response.bufferFactory().wrap(bytes);
                    sink.next(buffer.readPosition(skip));
                }
            }
        });
        return response.writeAndFlushWith(body.map(Mono::just));
    }

    @PostMapping(value = "/sse", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> sse(@RequestBody Request req,
            @RequestHeader(name = "Last-Event-ID", defaultValue = "0") long last,
            ServerHttpResponse response) {
        if (last < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        response.getHeaders().setCacheControl("no-store");
        // 先从完整历史编号，再跳过已收到的事件，保证重连后序号不变。
        return events(req).index().skip(last).map(pair -> {
            var event = pair.getT2();
            return ServerSentEvent.<String>builder()
                    .id(Long.toString(pair.getT1() + 1))
                    .event(event.event()).data(event.data()).build();
        });
    }
}
```

### 前端：共用重试逻辑

将下面这段代码和后面任选一种续传代码一起放进开头 HTML 的 module 脚本，替换原来的 bindHttp 调用。首次失败后依次等待 1、2、4 秒，最多重试三次。用户点击停止、收到业务错误或缓存过期时不重试。示例只处理当前页面内的网络中断。

```js
const conversationId = crypto.randomUUID();
class StopRetry extends Error {}

async function resume(question, signal, read) {
  const requestId = crypto.randomUUID();
  let accepted = false;
  const post = async (path, headers) => {
    const res = await fetch("/api/chat/resume/" + path, {
      method: "POST", signal,
      headers: {"Content-Type": "application/json", ...headers},
      body: JSON.stringify({conversationId, requestId,
        question: accepted ? undefined : question})
    });
    if (res.status === 410) throw new StopRetry("缓存已过期，请重新提问");
    if (!res.ok) {
      if ([502, 503, 504].includes(res.status)) throw new Error("网关暂不可用");
      throw new StopRetry("HTTP " + res.status);
    }
    accepted = true;
    return res.body;
  };
  for (let attempt = 0; ; attempt++) {
    signal.throwIfAborted();
    try {
      await read(post);
      return;
    } catch (err) {
      signal.throwIfAborted();
      if (err instanceof StopRetry || attempt >= 3) throw err;
      await new Promise((resolve, reject) => {
        const cancel = () => { clearTimeout(timer); reject(signal.reason); };
        const timer = setTimeout(() => {
          signal.removeEventListener("abort", cancel);
          resolve();
        }, 1000 * 2 ** attempt);
        signal.addEventListener("abort", cancel, {once: true});
      });
    }
  }
}
```

### 纯文本续传：按 UTF-8 字节偏移

每次重连创建新的解码器。只累计已经完整解码并展示的字符对应的字节数。断线时尚未解码的半个汉字会从服务端重新取得。不要用 JavaScript 的 string.length 计算字节数。

```js
bindHttp(async (question, signal) => {
  let offset = 0;
  const encoder = new TextEncoder();
  await resume(question, signal, async post => {
    const body = await post("text?offset=" + offset, {Accept: "text/plain"});
    if (!body) return;
    const reader = body.pipeThrough(new TextDecoderStream("utf-8", {
      fatal: true, ignoreBOM: true
    })).getReader();
    try {
      while (true) {
        const {value, done} = await reader.read();
        if (done) return;
        answer.append(value);
        offset += encoder.encode(value).byteLength;
      }
    } finally {
      reader.releaseLock();
    }
  });
});
```

纯文本流只能对浏览器检测到的中断执行重试。如果代理把截断的响应正常结束，前端无法仅凭 EOF 确认答案是否完整。需要严格检查时，可增加独立的完成状态查询，或使用下面带 done 事件的 SSE。

### SSE 续传：按事件 ID 补发

原生 EventSource 会在可重连的断线后自动发起 GET，并在有事件 ID 时带上 Last-Event-ID。服务端仍需要保存事件并按 ID 补发。若使用原生 EventSource，收到业务 done 后还要调用 close()，否则正常结束后也可能再次连接。

本项目用 POST + fetch，因此由前端保存序号、发请求和控制重试。示例中每次重连都重新创建解析器，丢弃上一连接未完成的半个事件。收到完整的 done 后才认为成功。**这里必须使用新增的 /resume/sse 路径**，原有 /stream 不提供事件回放。

```js
import {createParser} from "https://esm.sh/eventsource-parser@3";

bindHttp(async (question, signal) => {
  let last = 0;
  await resume(question, signal, async post => {
    const body = await post("sse", {
      Accept: "text/event-stream", "Last-Event-ID": String(last)
    });
    if (!body) throw new Error("响应流为空");
    let finished = false;
    const parser = createParser({
      onEvent({id, event, data}) {
        const n = Number(id);
        if (!Number.isSafeInteger(n) || n < 1) throw new StopRetry("缺少有效事件 ID");
        if (n <= last) return;
        if (n !== last + 1) throw new Error("事件不连续");
        if (event === "error") throw new StopRetry(data);
        if (event === "message") answer.append(data);
        if (event === "done") finished = true;
        last = n;
      }
    });
    const reader = body.pipeThrough(new TextDecoderStream()).getReader();
    try {
      while (!finished) {
        const {value, done} = await reader.read();
        if (done) throw new Error("未收到 done，尝试续传");
        parser.feed(value);
      }
    } finally {
      await reader.cancel().catch(() => {});
    }
  });
});
```

### GET 订阅：浏览器原生 EventSource 自动重连

如果希望浏览器负责解析 SSE 和断线重连，可以把提问和收回答分开。先用 POST 提交 JSON，再用原生 EventSource 发起 GET 订阅。这样 URL 中只包含 ID，问题正文留在请求体中。上一节的 POST + fetch 方案只需要一次请求，适合需要自定义 Authorization 请求头的场景。

#### 后端

将下面两个方法放入本章的 `ResumeChatController` 类中，复用它的 events、sse 和缓存。POST 启动一次生成，GET 只订阅已有任务。即使模型在 GET 到达前就输出了第一段，缓存也能补发。示例中 POST 成功表示任务已启动，生成可能仍在进行。

```java
@PostMapping("/start")
@ResponseStatus(HttpStatus.ACCEPTED)
public void start(@RequestBody Request req) {
    if (req.question() == null || req.question().isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    // 主动启动缓存流，让生成过程独立于 GET 连接。
    events(req).subscribe();
}

@GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public Flux<ServerSentEvent<String>> subscribe(
        @RequestParam("conversationId") UUID conversationId,
        @RequestParam("requestId") UUID requestId,
        @RequestHeader(name = "Last-Event-ID", defaultValue = "0") long last,
        ServerHttpResponse response) {
    return sse(new Request(conversationId, requestId, null), last, response);
}
```

#### 前端

直接放入开头的 HTML 模板。这个版本自行处理提交，不要再粘贴其他示例的 bindHttp 调用或共用重试逻辑。只有提交问题使用 fetch，接收回答完全交给浏览器，无需安装解析器。

```js
const conversationId = crypto.randomUUID();
form.onsubmit = async e => {
  e.preventDefault();
  const question = input.value.trim();
  if (!question || send.disabled) return;
  const requestId = crypto.randomUUID();
  const controller = new AbortController();
  let source;
  answer.textContent = "";
  busy(true);

  function finish(note = "") {
    source?.close();
    if (note) answer.append("\n" + note);
    busy(false);
  }
  stop.onclick = () => {
    if (source) finish("已停止接收");
    else controller.abort();
  };

  try {
    const res = await fetch("/api/chat/resume/start", {
      method: "POST",
      headers: {"Content-Type": "application/json"},
      body: JSON.stringify({conversationId, requestId, question}),
      signal: controller.signal
    });
    if (!res.ok) throw new Error("提交失败，HTTP " + res.status);
    const query = new URLSearchParams({conversationId, requestId});
    source = new EventSource("/api/chat/resume/events?" + query);
    source.addEventListener("message", event => answer.append(event.data));
    source.addEventListener("done", () => finish());
    source.onerror = event => {
      // 服务端的 event:error 带 data，网络错误触发的是普通 Event。
      if (event instanceof MessageEvent) {
        finish(event.data);
      } else if (source.readyState === EventSource.CLOSED) {
        finish("订阅已关闭，请检查任务是否过期");
      } else {
        console.info("连接中断，浏览器将自动重连");
      }
    };
  } catch (err) {
    finish(err.name === "AbortError" ? "已停止" : err.message);
  }
};
```

**怎样验证自动重连**：让回答生成得长一些，在 Network 面板中断开再恢复网络。应看到一次 POST 和多次 GET。如果断开前收到过带 id 的事件，自动重连的 GET 会带上 Last-Event-ID。收到 done 后必须调用 close()，否则浏览器可能继续重连。手动刷新页面或重新创建 EventSource 不会继承旧对象的事件 ID。

原生 EventSource 不能自定义请求头。同源场景可使用登录 Cookie，服务端仍须核验用户对该任务的访问权限。不要把访问令牌放入 URL。这里的停止按钮仅停止接收，已经启动的生成仍可能继续计费。

### 验证与限制

1. 让模型生成一段较长的中文回答。在浏览器开发者工具 Network 中短暂选择 Offline 再恢复网络，或主动中断测试代理的连接。检查重试请求的 requestId 保持不变，纯文本 offset 或 SSE 的 Last-Event-ID 大于零，回答没有重复或缺字。
2. 点击停止后检查没有重试请求。这里停止的是浏览器接收。为了允许断线恢复，服务端仍会继续生成，可能继续计费。真正取消生成需要额外的取消接口和上游取消逻辑。
3. 示例把单轮完整输出缓存在 JVM，终止后保留 5 分钟，连续 90 秒无事件则超时。它没有限制并发数和总输出大小。只适合本地演示。生产环境应限制缓存容量和生成时长，绑定登录用户，校验偏移量，并用共享存储和原子去重处理多实例请求。
4. 缓存只在当前进程有效。进程重启后已确认的请求会收到 410。如果第一次连响应头也没收到，且恢复前服务端丢失了缓存，重发原问题仍可能重复执行。含写操作的工具需要单独的持久化幂等记录。


## 上线前的检查

1. **验证实时性**。在浏览器网络面板观察首条消息到达时间。若回答总是一次出现，先检查前端是否等待整个响应，再检查反向代理的响应缓冲、压缩和空闲超时。
2. **验证会话隔离**。用两个会话分别提问并追问。当前工程默认只监听本机。对外部署前需将会话与登录用户绑定，校验会话归属。WebSocket 还需校验 Origin，使用 HTTPS 和 WSS。
3. **区分生成结束和连接断开**。本项目 SSE 以 done 为成功标志。中途断开应提示用户，避免自动重复提交有副作用的请求。
4. **按实际功能选择**。普通聊天保留 SSE。若仅需要在生成中追加一次用户确认，可先试 SSE 配合单独的确认接口。只有当双向消息持续发生时，才需要为 WebSocket 的连接管理付出额外成本。

## 参考资料

- [MDN · 使用服务器发送事件](https://developer.mozilla.org/zh-CN/docs/Web/API/Server-sent_events/Using_server-sent_events)
- [MDN · Fetch 响应流](https://developer.mozilla.org/en-US/docs/Web/API/Fetch_API/Using_Fetch#streaming_the_response_body)
- [Spring WebFlux · WebSocket](https://docs.spring.io/spring-framework/reference/web/webflux-websocket.html)
- [eventsource-parser](https://github.com/rexxars/eventsource-parser)

## SSE GET frontend page

Save the following page as `src/main/resources/static/sse-get.html`. Start the application and open `http://127.0.0.1:8080/sse-get.html`. It submits a question with `POST /api/chat/resume/start`, then receives events with native `EventSource` from `GET /api/chat/resume/events`. The browser automatically retries a dropped EventSource connection. The server must assign increasing event IDs so the browser can send `Last-Event-ID` after reconnecting and the server can replay missed events.

```html
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>SSE GET Chat</title>
</head>
<body>
  <form id="chat-form">
    <input id="question" required placeholder="?????">
    <button id="send">??</button>
    <button id="stop" type="button" disabled>??</button>
  </form>
  <pre id="answer"></pre>
  <script>
    const form = document.querySelector('#chat-form');
    const question = document.querySelector('#question');
    const answer = document.querySelector('#answer');
    const send = document.querySelector('#send');
    const stop = document.querySelector('#stop');
    const conversationId = crypto.randomUUID();
    let source;
    let finished = false;

    function closeStream(message = '') {
      source?.close();
      source = undefined;
      finished = true;
      send.disabled = false;
      stop.disabled = true;
      if (message) answer.textContent += `\n${message}`;
    }

    stop.onclick = () => closeStream('Connection closed');
    form.onsubmit = async event => {
      event.preventDefault();
      const text = question.value.trim();
      if (!text || source) return;
      answer.textContent = '';
      send.disabled = true;
      stop.disabled = false;
      finished = false;
      const requestId = crypto.randomUUID();
      try {
        const response = await fetch('/api/chat/resume/start', {
          method: 'POST',
          headers: {'Content-Type': 'application/json'},
          body: JSON.stringify({conversationId, requestId, question: text})
        });
        if (!response.ok) throw new Error(`?????HTTP ${response.status}`);
        const query = new URLSearchParams({conversationId, requestId});
        source = new EventSource(`/api/chat/resume/events?${query}`);
        source.addEventListener('message', event => answer.textContent += event.data);
        source.addEventListener('done', () => closeStream());
        source.addEventListener('error', event => {
          // Keep the stream open on a transient network error. EventSource retries automatically.
          if (event instanceof MessageEvent && event.data) {
            closeStream(event.data);
          } else if (source?.readyState === EventSource.CONNECTING) {
            answer.textContent += '\nConnection lost, reconnecting...';
          } else if (source?.readyState === EventSource.CLOSED && !finished) {
            closeStream('Connection closed');
          }
        });
      } catch (error) {
        closeStream(error.message);
      }
    };
  </script>
</body>
</html>
```
Server events must include increasing `id` values, for example `id: 12`. After reconnecting, the browser sends `Last-Event-ID: 12`. The server should replay events after that ID. Once `done` is received, the frontend calls `close()` and stops reconnecting.
