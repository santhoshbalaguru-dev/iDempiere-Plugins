package com.santhoshbalaguru.aiassistant;

import org.adempiere.webui.factory.IUserPanelMenu;
import org.adempiere.webui.panel.UserPanelMenu;
import org.zkoss.zk.ui.Component;
import org.zkoss.zk.ui.Page;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zul.Button;

/**
 * Adds (1) a header menu entry and (2) a floating chat button that both toggle the chat panel.
 * The header entry is the documented, safe hook; the floating button is the part to verify on iDempiere 13.
 */
public class ChatMenuImplementation implements IUserPanelMenu {

	private static final String FAB_ID = "aiAssistantFab";

	private Component headerComponent;
	private ChatPanel panel;

	@Override
	public UserPanelMenu[] getMenus() {
		// TODO(v13): check UserPanelMenu in the 13 source for how the id is set, and use a Msg key instead of a literal.
		UserPanelMenu menu = UserPanelMenu.getWithoutImage(
				"AI Assistant", "desktop-header-font link", "Ask the AI assistant");
		return new UserPanelMenu[] { menu };
	}

	@Override
	public void setComponent(Component component) {
		this.headerComponent = component;
		attachFloatingButton();
	}

	@Override
	public void onEvent(Event event) throws Exception {
		// TODO(v13): once the menu id is known, ignore events from other entries.
		togglePanel();
	}

	private void attachFloatingButton() {
		Page page = headerComponent != null ? headerComponent.getPage() : null;
		if (page == null || page.getFellowIfAny(FAB_ID) != null)
			return; // no page yet, or already attached

		Button fab = new Button("\uD83D\uDCAC");
		fab.setId(FAB_ID);
		fab.setTooltiptext("AI Assistant");
		fab.setStyle("position:fixed;right:24px;bottom:24px;width:56px;height:56px;"
				+ "border-radius:50%;font-size:24px;cursor:pointer;z-index:10000;");
		fab.addEventListener(Events.ON_CLICK, e -> togglePanel());
		fab.setPage(page); // root-level component, fixed-positioned by CSS
	}

	private void togglePanel() {
		Page page = headerComponent != null ? headerComponent.getPage() : null;
		if (page == null)
			return;
		if (panel != null && panel.getPage() != null) {
			panel.detach(); // closing = detach; reopen builds a fresh panel
			panel = null;
			return;
		}
		panel = new ChatPanel();
		panel.setPage(page);
		panel.doOverlapped();
	}
}
