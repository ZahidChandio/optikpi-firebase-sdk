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
 * Handles a tap on a push: reports it and resolves to where it leads (null: just opens the app).
 * The impression is reported too, since a push the OS drew never reached the SDK (OptiKPI
 * counts it once). A dismiss button is not a click.
 */
export async function handleTap({ data, config, tracker, buttonIndex = null }) {
  debug(`push tapped, button ${buttonIndex}, trackingId ${payload.trackingId(data)}`);
  const reports = [tracker.track(data, IMPRESSION)];
  let target = null;
  if (buttonIndex != null) {
    const button = payload.buttons(data)[buttonIndex];
    if (button && button.type !== "dismiss") {
      target = payload.buttonTarget(button, config);
      reports.push(tracker.track(data, CLICK));
    }
  } else {
    target = payload.tapTarget(data);
    if (payload.shouldTrackTapClick(data)) reports.push(tracker.track(data, CLICK));
  }
  await Promise.all(reports);
  return target;
}
