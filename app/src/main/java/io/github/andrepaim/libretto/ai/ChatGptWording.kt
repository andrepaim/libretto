package io.github.andrepaim.libretto.ai

/**
 * OpenAI's wording rules for an app that uses the person's ChatGPT plan, for the screens to use as
 * they are. Source: "Sign in with ChatGPT" UI and UX guidelines,
 * https://developers.openai.com/siwc/ui-ux-guidelines, read on 30 November 2026 through a
 * summarising tool (docs/phase0-desk-checks.md section 2): the sign-in button is labelled
 * "Continue with ChatGPT"; while requests use the plan the app shows "Using ChatGPT plan" with a
 * "Manage usage" link; and the app must "Distinguish ChatGPT plan usage from your app's own
 * subscription or charges" (Libretto has none; it should say that nothing is charged by Libretto).
 *
 * Facts a consent screen may rely on, from the same reading: the connection "does not grant access
 * to their ChatGPT conversations or other account context" (https://developers.openai.com/siwc/token-sharing-open-source);
 * "App usage counts toward your existing plan limits", the person can cap each app's weekly use
 * between 10% and 100%, and can disconnect an app in ChatGPT's settings
 * (https://learn.chatgpt.com/docs/sign-in-with-chatgpt). Signing out in Libretto removes the tokens
 * from the phone; it does not disconnect the app on OpenAI's side.
 */
object ChatGptWording {
    /** The sign-in button's label. */
    const val CONTINUE_WITH_CHATGPT = "Continue with ChatGPT"

    /** Shown wherever requests use the person's plan. */
    const val USING_CHATGPT_PLAN = "Using ChatGPT plan"

    /** The link shown with [USING_CHATGPT_PLAN]. */
    const val MANAGE_USAGE = "Manage usage"

    /**
     * Where [MANAGE_USAGE] leads. Provisional: the desk check recorded the rule but not the address
     * the guidelines give for the link, so this is OpenAI's page for users of the feature, which
     * explains the per-app cap and disconnecting (https://learn.chatgpt.com/docs/sign-in-with-chatgpt).
     * To be confirmed against the guidelines page before release.
     */
    const val MANAGE_USAGE_URL = "https://learn.chatgpt.com/docs/sign-in-with-chatgpt"
}
