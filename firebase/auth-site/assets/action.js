// auth.edgr.in/action: finishes the links in heycam's account emails (Firebase Auth action links).
// It talks only to Google's Identity Toolkit API (the CSP in firebase.json allows nothing else), puts text on the page
// only through textContent, and accepts only edgr-accounts' API key: the key comes from the link, and its SHA-256
// must match KEY_SHA256, so a link made for another Firebase project does nothing here.
"use strict";

(() => {
  const KEY_SHA256 = "93cda4b8146322441c5a3ba49c1f26181446edf7b254a4916a449c4430d39227";
  const API = "https://identitytoolkit.googleapis.com/v1/accounts:";
  const MIN_PASSWORD = 10; // feature/account EmailFormViewModels.MIN_PASSWORD

  const $ = (id) => document.getElementById(id);
  const params = new URLSearchParams(location.search);
  const oobCode = params.get("oobCode") || "";
  const apiKey = params.get("apiKey") || "";

  // The code must not linger in history, bookmarks or screenshots of the address bar.
  if (oobCode) history.replaceState(null, "", location.pathname);

  function show(tone, title, lede, { next = false } = {}) {
    $("badge").dataset.tone = tone;
    $("title").textContent = title;
    $("lede").textContent = lede || "";
    $("next").hidden = !next;
    document.title = title + " · heycam";
  }

  class ApiError extends Error {}

  async function call(method, body) {
    let res;
    try {
      res = await fetch(API + method + "?key=" + encodeURIComponent(apiKey), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
        credentials: "omit",
        referrerPolicy: "no-referrer",
        cache: "no-store",
      });
    } catch {
      throw new ApiError("NETWORK");
    }
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(String(data?.error?.message || "UNKNOWN").split(" ")[0].split(":")[0]);
    return data;
  }

  function fail(err) {
    const code = err instanceof ApiError ? err.message : "UNKNOWN";
    if (code === "EXPIRED_OOB_CODE" || code === "INVALID_OOB_CODE") {
      show("bad", "This link has expired", "Each link works once, for a short time. Ask heycam for a new one.");
    } else if (code === "USER_DISABLED") {
      show("bad", "This account is turned off", "Write to support@edgr.in and we'll help.");
    } else if (code === "NETWORK") {
      show("bad", "You're offline", "Check your connection, then open the link again.");
    } else {
      show("bad", "Something went wrong", "Open the link again, or write to support@edgr.in.");
    }
  }

  async function keyIsOurs() {
    if (!/^AIza[0-9A-Za-z_-]{35}$/.test(apiKey)) return false;
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(apiKey));
    const hex = Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
    return hex === KEY_SHA256;
  }

  function resetForm(email) {
    show("key", "Choose a new password", email ? "For " + email : "");
    const form = $("reset");
    const input = $("password");
    const hint = $("hint");
    const save = $("save");
    const peek = $("peek");
    form.hidden = false;
    input.focus();

    peek.addEventListener("click", () => {
      const showing = input.type === "text";
      input.type = showing ? "password" : "text";
      peek.textContent = showing ? "Show" : "Hide";
      peek.setAttribute("aria-pressed", String(!showing));
      input.focus();
    });

    input.addEventListener("input", () => {
      hint.classList.remove("bad");
      hint.textContent = "At least " + MIN_PASSWORD + " characters.";
    });

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const password = input.value;
      if (password.length < MIN_PASSWORD) {
        hint.classList.add("bad");
        hint.textContent = "Use at least " + MIN_PASSWORD + " characters.";
        input.focus();
        return;
      }
      save.disabled = true;
      save.textContent = "Saving…";
      try {
        await call("resetPassword", { oobCode, newPassword: password });
        input.value = "";
        form.hidden = true;
        show("ok", "Password changed", "Sign in to heycam with your new password.");
      } catch (err) {
        save.disabled = false;
        save.textContent = "Save password";
        if (err instanceof ApiError && err.message === "WEAK_PASSWORD") {
          hint.classList.add("bad");
          hint.textContent = "That password is too easy to guess. Try a longer one.";
          input.focus();
        } else if (err instanceof ApiError && err.message === "NETWORK") {
          hint.classList.add("bad");
          hint.textContent = "You're offline. Check your connection and try again.";
        } else {
          form.hidden = true;
          fail(err);
        }
      }
    });
  }

  async function run() {
    if (!oobCode) {
      show("bad", "Nothing to do here", "This page opens from the links in heycam's emails.", { next: true });
      return;
    }
    if (!(await keyIsOurs())) {
      show("bad", "This link isn't from heycam", "Open the link from heycam's email again.");
      return;
    }

    // Reading the code tells us what it is for and does not use it up.
    const info = await call("resetPassword", { oobCode });
    switch (info.requestType) {
      case "PASSWORD_RESET":
        resetForm(info.email);
        break;
      case "VERIFY_EMAIL":
        await call("update", { oobCode });
        show("ok", "Email confirmed", "You're all set. Go back to heycam.");
        break;
      case "VERIFY_AND_CHANGE_EMAIL":
        await call("update", { oobCode });
        show("ok", "Email changed", info.newEmail ? "You now sign in with " + info.newEmail + "." : "");
        break;
      case "RECOVER_EMAIL":
        await call("update", { oobCode });
        show("ok", "Email restored",
          (info.email ? "Your account is back on " + info.email + ". " : "") +
          "If you didn't ask for the change, reset your password in heycam.");
        break;
      default:
        show("bad", "This link isn't supported", "Write to support@edgr.in and we'll help.");
    }
  }

  run().catch(fail);
})();
