package com.santhoshbalaguru.aiassistant;

import org.zkoss.zk.ui.event.Events;
import org.zkoss.zk.ui.util.Clients;
import org.zkoss.zul.Button;
import org.zkoss.zul.Div;
import org.zkoss.zul.Label;
import org.zkoss.zul.Textbox;

/** The chat itself: message list, input box and Send button. Used by both the floating panel and the menu form. */
public class ChatView extends Div {

	private static final long serialVersionUID = 1L;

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
		String question = input.getValue() == null ? "" : input.getValue().trim();
		if (question.isEmpty())
			return;
		input.setValue("");
		addBubble(question, true);

		String answer;
		try {
			// Blocks this user's request until the service answers (60s max). Fine for a first version.
			answer = AssistantClient.ask(question);
		} catch (Exception ex) {
			answer = "Sorry, the assistant could not be reached: " + ex.getMessage();
		}
		addBubble(answer, false);
	}

	private void addBubble(String text, boolean fromUser) {
		Div bubble = new Div();
		bubble.setStyle("margin:4px 0;padding:6px 10px;border-radius:10px;max-width:85%;white-space:pre-wrap;"
				+ (fromUser ? "background:#dbeafe;margin-left:auto;" : "background:#f1f1f1;"));
		bubble.appendChild(new Label(text)); // Label escapes HTML, so model output cannot inject markup
		messages.appendChild(bubble);
		Clients.scrollIntoView(bubble);
	}
}