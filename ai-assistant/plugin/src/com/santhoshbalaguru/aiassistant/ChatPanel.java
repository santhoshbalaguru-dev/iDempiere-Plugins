package com.santhoshbalaguru.aiassistant;

import org.zkoss.zul.Window;

/** Non-modal floating chat window. */
public class ChatPanel extends Window {

	private static final long serialVersionUID = 1L;

	public ChatPanel() {
		setTitle("AI Assistant");
		setClosable(true);
		setSizable(true);
		setWidth("380px");
		setHeight("560px");
		setPosition("right,bottom");
		appendChild(new ChatView("500px"));
	}
}