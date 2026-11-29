package com.santhoshbalaguru.aiassistant;

import org.zkoss.zk.ui.event.Events;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.zkoss.zk.ui.Desktop;
import org.zkoss.zk.ui.Executions;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.EventListener;
import org.zkoss.zk.ui.util.Clients;
import org.zkoss.zul.Button;
import org.zkoss.zul.Div;
import org.zkoss.zul.Label;
import org.zkoss.zul.Textbox;

/** The chat itself: message list, input box and Send button. Used by both the floating panel and the menu form. */
public class ChatView extends Div {

	private static final long serialVersionUID = 1L;
	private static final ExecutorService POOL = Executors.newCachedThreadPool();
	private boolean busy;
	private String conversationId;

	private final Div messages = new Div();
	private final Textbox input = new Textbox();

	public ChatView(String cssHeight) {
		setStyle("display:flex;flex-direction:column;width:100%;height:" + cssHeight + ";");

		messages.setStyle("flex:1;overflow-y:auto;padding:8px;");
		appendChild(messages);

		Div bar = new Div();
		bar.setStyle("display:flex;gap:6px;padding:8px;border-top:1px solid #ddd;");
		input.setHflex("1");
		input.setPlaceholder("Ask about your ERP data...");
		Button send = new Button("Send");
		bar.appendChild(input);
		bar.appendChild(send);
		appendChild(bar);

		input.addEventListener(Events.ON_OK, e -> send());
		send.addEventListener(Events.ON_CLICK, e -> send());

		addBubble("Hi! Ask me a question about your ERP data.", false);
	}

	private void send() {
		String raw = input.getRawText();
		String question = raw == null ? "" : raw.trim();
		if (question.isEmpty() || busy)
			return;
		input.setRawValue("");
		addBubble(question, true);

		busy = true;
		Div waiting = addBubble("Thinking...", false);
		Desktop desktop = getDesktop();
		desktop.enableServerPush(true);

		String convId = conversationId; // read here, on the event thread, not inside the background lambda
		CompletableFuture.supplyAsync(() -> {
			try {
				return AssistantClient.ask(question, convId);
			} catch (Exception ex) {
				return new AssistantClient.Reply(convId, "Sorry, the assistant could not be reached: " + ex.getMessage());
			}
		}, POOL).thenAccept(reply -> {
			try {
				// Runs back on the ZK event thread, where touching components is allowed.
				Executions.schedule(desktop, (EventListener<Event>) e -> {
					waiting.detach();
					if (reply.conversationId() != null)
						conversationId = reply.conversationId();
					addBubble(reply.answer(), false);
					busy = false;
				}, new Event("onAssistantReply"));
			} catch (Exception ignored) {
				// The browser tab was closed; nobody is waiting for the answer.
			}
		});
	}
	
	private Div addBubble(String text, boolean fromUser) {
		Div bubble = new Div();
		bubble.setStyle("margin:4px 0;padding:6px 10px;border-radius:10px;max-width:85%;white-space:pre-wrap;"
				+ (fromUser ? "background:#dbeafe;margin-left:auto;" : "background:#f1f1f1;"));
		bubble.appendChild(new Label(text)); // Label escapes HTML, so model output cannot inject markup
		messages.appendChild(bubble);
		Clients.scrollIntoView(bubble);
		return bubble;
	}
}