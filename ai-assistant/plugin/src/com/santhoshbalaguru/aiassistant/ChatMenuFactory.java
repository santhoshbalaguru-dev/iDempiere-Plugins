package com.santhoshbalaguru.aiassistant.ui;

import org.adempiere.webui.factory.IUserPanelMenu;
import org.adempiere.webui.factory.IUserPanelMenuFactory;

/** Registered as an OSGi service (see OSGI-INF) so the WebUI header asks us for extra menus. */
public class ChatMenuFactory implements IUserPanelMenuFactory {

	@Override
	public IUserPanelMenu getImplementation() {
		return new ChatMenuImplementation();
	}
}
