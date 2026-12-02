jest.mock("axios", () => jest.requireActual("axios/dist/node/axios.cjs"));

import axios from "axios";
import "./AxiosApi";
import {
  storeLoginTokens,
  clearAuthSession,
  getAccessToken,
} from "./AxiosApi";

const API = "http://localhost:8111/api/private";
const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
const response = (config, data = {}) => ({
  status: 200, data, config, headers: {},
});
const failure = (config, status) => new axios.AxiosError(
  "test request failure", "ERR_BAD_RESPONSE", config, null,
  { status, data: {}, headers: {}, config },
);
const flushUntil = async predicate => {
  for (let i = 0; i < 100; i++) {
    if (predicate()) return;
    await Promise.resolve();
  }
  throw new Error("Expected adapter stage was not reached");
};

let originalAdapter;
beforeEach(() => {
  originalAdapter = axios.defaults.adapter;
  localStorage.clear();
  window.history.replaceState({}, "", "/");
  window.alert = jest.fn();
  storeLoginTokens("A-access");
});
afterEach(() => {
  axios.defaults.adapter = originalAdapter;
  jest.restoreAllMocks();
});

test("Access Token is kept in memory and never written to Web Storage", () => {
  expect(getAccessToken()).toBe("A-access");
  expect(localStorage.getItem("accessToken")).toBeNull();
  expect(localStorage.getItem("refreshToken")).toBeNull();
});

test("concurrent 401 responses share one CSRF-protected cookie refresh", async () => {
  const refresh = deferred();
  const calls = [];
  let refreshCount = 0;
  axios.defaults.adapter = jest.fn(config => {
    calls.push(config);
    if (config.url.endsWith("/csrf")) return Promise.resolve(response(config, { token: "csrf-value" }));
    if (config.url.endsWith("/reissue")) {
      refreshCount++;
      return refresh.promise;
    }
    if (config._retry) return Promise.resolve(response(config, { ok: true }));
    return Promise.reject(failure(config, 401));
  });

  const requests = [axios.get(API), axios.get(API), axios.get(API)];
  await flushUntil(() => refreshCount === 1);

  const reissueRequest = calls.find(config => config.url.endsWith("/reissue"));
  expect(reissueRequest.method).toBe("post");
  expect(String(reissueRequest.data || "")).not.toContain("refreshToken");
  expect(reissueRequest.withCredentials).toBe(true);
  expect(reissueRequest.headers["X-XSRF-TOKEN"]).toBe("csrf-value");

  refresh.resolve(response(reissueRequest, { accessToken: "A-new-access" }));
  const results = await Promise.all(requests);
  expect(results.every(result => result.status === 200)).toBe(true);
  expect(refreshCount).toBe(1);
  expect(getAccessToken()).toBe("A-new-access");
  expect(localStorage.getItem("refreshToken")).toBeNull();
});

test("a stale refresh response cannot overwrite a newer login session", async () => {
  const refresh = deferred();
  let refreshConfig;
  axios.defaults.adapter = config => {
    if (config.url.endsWith("/csrf")) return Promise.resolve(response(config, { token: "csrf-value" }));
    if (config.url.endsWith("/reissue")) { refreshConfig = config; return refresh.promise; }
    return Promise.reject(failure(config, 401));
  };

  const pending = axios.get(API).catch(error => error);
  await flushUntil(() => Boolean(refreshConfig));
  storeLoginTokens("B-access");

  refresh.resolve(response(refreshConfig, { accessToken: "stale-access" }));
  expect((await pending).code).toBe("MOMO_AUTH_SESSION_CHANGED");
  expect(getAccessToken()).toBe("B-access");
});

test("temporary refresh failures preserve the current in-memory session", async () => {
  axios.defaults.adapter = config => {
    if (config.url.endsWith("/csrf")) return Promise.resolve(response(config, { token: "csrf-value" }));
    if (config.url.endsWith("/reissue")) return Promise.reject(failure(config, 503));
    return Promise.reject(failure(config, 401));
  };

  await expect(axios.get(API)).rejects.toBeDefined();
  expect(getAccessToken()).toBe("A-access");
  expect(localStorage.getItem("accessToken")).toBeNull();
});

test("logout clears the in-memory token and changes the opaque cross-tab marker", () => {
  const previousMarker = localStorage.getItem("momo-auth-session-id");
  clearAuthSession();

  expect(getAccessToken()).toBeNull();
  expect(localStorage.getItem("accessToken")).toBeNull();
  expect(localStorage.getItem("refreshToken")).toBeNull();
  expect(localStorage.getItem("momo-auth-session-id")).not.toBe(previousMarker);
});

test("social delete does not retry a one-use authorization code after a provider error", async () => {
  const calls = [];
  axios.defaults.adapter = config => {
    calls.push(config);
    return Promise.reject(failure(config, 502));
  };

  const { default: api } = require("./AxiosApi");
  await expect(api.socialDeleteComplete("google", "one-use-code", "state", {
    agreed: true,
    confirmation: "MOMO 회원 탈퇴",
  })).rejects.toMatchObject({ response: { status: 502 } });

  expect(calls).toHaveLength(1);
  expect(calls[0].headers.Authorization).toBe("Bearer A-access");
});

test("a delete callback restores memory authentication before sending its one-use code", async () => {
  clearAuthSession();
  const calls = [];
  axios.defaults.adapter = config => {
    calls.push(config);
    if (config.url.endsWith("/csrf")) return Promise.resolve(response(config, { token: "csrf-value" }));
    if (config.url.endsWith("/reissue")) return Promise.resolve(response(config, { accessToken: "restored-access" }));
    return Promise.resolve(response(config));
  };

  const { default: api } = require("./AxiosApi");
  await api.socialDeleteComplete("naver", "one-use-code", "state", {
    agreed: true,
    confirmation: "MOMO 회원 탈퇴",
  });

  expect(calls.map(config => new URL(config.url).pathname)).toEqual([
    "/api/auth/csrf",
    "/api/auth/reissue",
    "/api/auth/naver/delete/complete",
  ]);
  expect(calls[1].headers["X-XSRF-TOKEN"]).toBe("csrf-value");
  expect(calls[2].headers.Authorization).toBe("Bearer restored-access");
});
