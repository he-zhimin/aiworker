-- V223: Register HtmlDeckRenderTool as a built-in tool for the employee picker.

INSERT INTO aiworker_tool (id, name, display_name, description, tool_type, bean_name, icon, enabled, builtin, create_time, update_time, deleted)
VALUES (1000000029, 'HtmlDeckRenderTool', 'HTML Deck Render', 'Render constrained 1280x720 HTML slides to a manifest and PNG previews. Run scripts/build_html_deck.py from the deck-studio skill afterward to create a native editable PPTX. Remote resources are blocked.', 'builtin', 'htmlDeckRenderTool', 'HTML', TRUE, TRUE, NOW(), NOW(), 0)
ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, display_name=EXCLUDED.display_name, description=EXCLUDED.description, tool_type=EXCLUDED.tool_type, bean_name=EXCLUDED.bean_name, icon=EXCLUDED.icon, enabled=EXCLUDED.enabled, builtin=EXCLUDED.builtin, update_time=EXCLUDED.update_time, deleted=EXCLUDED.deleted;
