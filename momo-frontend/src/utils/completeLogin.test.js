jest.mock("../api/AxiosApi", () => ({ storeLoginTokens: jest.fn() }));
import { storeLoginTokens } from "../api/AxiosApi";
import { completeLogin } from "./completeLogin";

beforeEach(() => { localStorage.clear(); sessionStorage.clear(); jest.clearAllMocks(); });

test.each(["local-member", "kakao-generated"])("%s 로그인은 기존 회원정보·토큰 저장과 알림을 재사용한다", loginId => {
  const toast = jest.fn(); window.addEventListener("momo-toast", toast);
  try {
    completeLogin({ loginId, nickname: "검증회원", accessToken: "test-access", refreshToken: "test-refresh" });
    expect(localStorage.getItem("username")).toBeNull();
    expect(localStorage.getItem("nickname")).toBeNull();
    expect(storeLoginTokens).toHaveBeenCalledWith("test-access");
    expect(toast).toHaveBeenCalledTimes(1);
  } finally { window.removeEventListener("momo-toast", toast); }
});

test("Refresh Token JSON이 없어도 HttpOnly 쿠키로 전달된 로그인은 완료한다", () => {
  expect(completeLogin({ loginId: "other", accessToken: "test-access" })).toBe("회원");
  expect(storeLoginTokens).toHaveBeenCalledWith("test-access");
  expect(localStorage.getItem("username")).toBeNull();
  expect(localStorage.getItem("nickname")).toBeNull();
});

test("Access Token이 없으면 로그인 완료를 거부한다", () => {
  expect(() => completeLogin({ loginId: "other" })).toThrow();
  expect(storeLoginTokens).not.toHaveBeenCalled();
});
