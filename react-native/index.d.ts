// Types for @optikpi/push-react-native. The SDK is plain JavaScript (src/), so no build step.

import type { FirebaseMessagingTypes } from "@react-native-firebase/messaging";
import type { Event, InitialNotification } from "@notifee/react-native";

export type AppLinks = Record<string, string>;

export interface PushConfig {
  /** Your endpoint that forwards impression and click reports to OptiKPI. Null sends none. */
  trackUrl?: string | null;
  /** `app://<name>` button links (deeplink actions) to the path or URL to open. */
  appLinks?: AppLinks;
  /** Custom action name (from a button's `custom` action) to the path or URL to open. */
  customActionRoutes?: AppLinks;
  /** Extra headers on each report, such as your API key. */
  trackingHeaders?: Record<string, string>;
  /**
   * Push data keys copied into each report's body, such as "environment", so a report goes where
   * its push came from. Kept with reports that wait for a resend.
   */
  reportFields?: string[];
  /** Android small icon: a drawable or mipmap resource name. Default "ic_launcher". */
  androidSmallIcon?: string;
  /**
   * Registers the SDK's FCM and Notifee background handlers, which ignore everything that isn't
   * OptiKPI's. Default false: call handleBackgroundMessage and handleBackgroundEvent from yours.
   */
  registerBackgroundHandlers?: boolean;
}

export interface StartOptions {
  /** Opens a tap's target: an app path such as "/wallet" or a web URL. Web URLs open in the browser without it. */
  onOpen?: ((target: string) => void | Promise<void>) | null;
  /** Called with the new FCM token; send it to your backend for OptiKPI. */
  onNewToken?: ((token: string) => void) | null;
  /**
   * Gets the Notifee launch notification when it isn't the SDK's: `notifee.getInitialNotification()`
   * is handed out once, and `start` reads it.
   */
  onOtherInitialNotification?: ((initial: InitialNotification) => void) | null;
  /** Same for Firebase's `getInitialNotification()`, when another sender's push launched the app. */
  onOtherInitialMessage?: ((message: FirebaseMessagingTypes.RemoteMessage) => void) | null;
}

export type PushData = Record<string, unknown>;

export interface PushButton {
  label: string;
  type: "deeplink" | "url" | "custom" | "dismiss" | string;
  value: string;
  customData: Record<string, string>;
}

export type PushStyleType = "plain" | "timer" | "progress" | "carousel" | "bannerOverlay";

export interface PushStyle {
  type: PushStyleType;
  endsAt: number | null;
  /** Timer: remove the notification at the end (`dismiss_on_expire`). */
  dismissOnExpire: boolean | null;
  progressValue: number | null;
  progressMax: number | null;
  progressDirection: "increment" | "decrement" | "static" | "indeterminate" | null;
  images: string[];
  /** Carousel: `transition` is `auto`. */
  autoRotate: boolean | null;
  textPosition: "top" | "center" | "bottom" | null;
}

export const VERSION: string;

export const OptikpiPush: {
  readonly VERSION: string;
  /** Call at the top of index.js, before AppRegistry.registerComponent. */
  configure(config?: PushConfig): void;
  /** Call once navigation is ready. Resolves to a function that stops listening. */
  start(options?: StartOptions): Promise<() => void>;
  /** Asks for notification permission (iOS, Android 13+). Resolves true when allowed. */
  requestPermission(): Promise<boolean>;
  /** The player's FCM token, or null. */
  getToken(): Promise<string | null>;
  /** Deletes the player's FCM token. */
  logout(): Promise<boolean>;
  /** Draws a push from sample data, without Firebase or reports. Resolves false when not shown. */
  showTest(data: PushData): Promise<boolean>;
  /** True for an FCM message's data that OptiKPI sent (a tracking id or `optikpiKey`). */
  isOptikpiPush(data: PushData | null | undefined): boolean;
  /** Draws an OptiKPI foreground push. Resolves false for other messages, left to the app. */
  handleMessage(message: FirebaseMessagingTypes.RemoteMessage): Promise<boolean>;
  /** For your own background message handler. Resolves false for messages that aren't OptiKPI's. */
  handleBackgroundMessage(message: FirebaseMessagingTypes.RemoteMessage): Promise<boolean>;
  /** For your own notifee.onBackgroundEvent handler. Resolves false for your app's own notifications. */
  handleBackgroundEvent(event: Event): Promise<boolean>;
  /** Logs each step to the console. */
  debug: boolean;
};

export namespace PushPayload {
  function toStringMap(data: PushData | null | undefined): Record<string, string>;
  function trackingId(data: Record<string, string>): string | null;
  function isOptikpiPush(data: Record<string, string>): boolean;
  function timerEnd(value: string | null): number | null;
  function isAppPath(value: string): boolean;
  function isSafeTarget(value: string): boolean;
  function withoutTrackingIds(data: Record<string, string>): Record<string, string>;
  function title(data: Record<string, string>): string | null;
  function body(data: Record<string, string>): string | null;
  function isWebUrl(value: string | null | undefined): boolean;
  function imageUrl(data: Record<string, string>): string | null;
  function bannerUrl(data: Record<string, string>): string | null;
  function firstCarouselImage(data: Record<string, string>): string | null;
  function carouselImages(data: Record<string, string>): string[];
  function read(data: Record<string, string>, key: string): string | null;
  function pushStyle(data: Record<string, string>): PushStyle;
  function progressText(value: number, max: number): string;
  function timerText(endsAt: number): string;
  function styledBody(text: string | null, style: PushStyle): string | null;
  function tapTarget(data: Record<string, string>): string | null;
  function shouldTrackTapClick(data: Record<string, string>): boolean;
  function buttons(data: Record<string, string>): PushButton[];
  function buttonTarget(button: PushButton, routes?: { appLinks?: AppLinks; customActionRoutes?: AppLinks }): string | null;
}

export default OptikpiPush;
