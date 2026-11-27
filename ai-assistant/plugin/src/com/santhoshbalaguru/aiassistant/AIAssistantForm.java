package com.santhoshbalaguru.aiassistant;

import org.adempiere.webui.panel.ADForm;

/** Full-size chat opened from the iDempiere menu (AD_Form + Menu entry). */
public class AIAssistantForm extends ADForm {

	private static final long serialVersionUID = 1L;

	@Override
	protected void initForm() {
		appendChild(new ChatView("calc(100vh - 160px)"));
	}
}