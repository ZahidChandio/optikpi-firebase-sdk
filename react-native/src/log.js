let isDebug = false;

export function setDebug(value) {
  isDebug = Boolean(value);
}

export function getDebug() {
  return isDebug;
}

/** What the SDK does (pushes, taps, reports). Off by default. */
export function debug(message) {
  if (isDebug) console.debug(`[OptikpiPush] ${message}`);
}

/** Something the app should know about (a failed report, a target nobody opens). */
export function warn(message) {
  console.warn(`[OptikpiPush] ${message}`);
}
