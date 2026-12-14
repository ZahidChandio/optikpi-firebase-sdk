import * as payload from "./payload.js";
import { CLICK, IMPRESSION } from "./tracker.js";
import { debug } from "./log.js";

/** A button's press action id is this plus its index in `data.buttons`. */
export const BUTTON_ACTION_PREFIX = "optikpi_button_";

/** The button index in a press action id (`optikpi_button_<index>`), or null. */
export function buttonIndexOf(actionId) {
  if (typeof actionId !== "string" || !actionId.startsWith(BUTTON_ACTION_PREFIX)) return null;
  const index = Number(actionId.slice(BUTTON_ACTION_PREFIX.length));
  return Number.isInteger(index) && index >= 0 ? index : null;
}

/**
 * Handles a tap on a push: returns where it leads (`target`, null: just opens the app) right away,
 * and `reports`, which settles once the impression and click are sent or kept. Open the target
 * first: the reports never hold up the tap. The impression is reported too, since a push the OS
 * drew never reached the SDK (OptiKPI counts it once). A dismiss button is not a click.
 */
export function handleTap({ data, config, tracker, buttonIndex = null }) {
  debug(`push tapped, button ${buttonIndex}, trackingId ${payload.trackingId(data)}`);
  let target = null;
  let isClick = false;
  if (buttonIndex != null) {
    const button = payload.buttons(data)[buttonIndex];
    if (button && button.type !== "dismiss") {
      target = payload.buttonTarget(button, config);
      isClick = true;
    }
  } else {
    target = payload.tapTarget(data);
    isClick = payload.shouldTrackTapClick(data);
  }
  const reports = Promise.all([
    tracker.track(data, IMPRESSION),
    isClick ? tracker.track(data, CLICK) : null,
  ]).then(() => undefined);
  return { target, reports };
}
