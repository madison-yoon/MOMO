import React from "react";
import { act, fireEvent, render, screen } from "@testing-library/react";
import Search from "./Search";
import AxiosApi from "../api/AxiosApi";

const mockNavigate = jest.fn();
let mockParams;
let mockObservers;
jest.mock("react-router-dom", () => ({ useNavigate: () => mockNavigate, useSearchParams: () => [mockParams] }));
jest.mock("../api/AxiosApi", () => ({ movieSearch: jest.fn(), moviesByGenre: jest.fn(), moviePosterStatuses: jest.fn() }));
jest.mock("../components/common/FavoriteStar", () => () => <span>관심 영화</span>);
const films = (count, offset = 0) => Array.from({ length: count }, (_, i) => ({ movieCode: String(20260001 + offset + i), title: `영화 ${offset + i + 1}`, releaseDate: "2024-01-01", genre: "드라마" }));
const page = (content, hasNext = false) => ({ data: { content, hasNext, page: 1, size: 10, totalCount: content.length } });
const flush = async () => { await act(async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); }); };
const start = async () => { await act(async () => { jest.advanceTimersByTime(300); }); await flush(); };
const more = async () => { await act(async () => { mockObservers.filter(o => o.active).forEach(o => o.callback([{ isIntersecting: true }])); }); await flush(); };
beforeEach(() => {
  jest.useFakeTimers(); jest.clearAllMocks(); sessionStorage.clear(); mockParams = new URLSearchParams("genre=드라마"); mockObservers = [];
  window.IntersectionObserver = jest.fn(callback => {
    const observer = { callback, active: true, observe: jest.fn(), disconnect: jest.fn(() => { observer.active = false; }) };
    mockObservers.push(observer); return observer;
  });
  AxiosApi.moviesByGenre.mockResolvedValue(page([]));
  AxiosApi.movieSearch.mockResolvedValue(page([]));
  AxiosApi.moviePosterStatuses.mockResolvedValue({ data: [] });
});
afterEach(() => { jest.clearAllTimers(); jest.useRealTimers(); delete window.IntersectionObserver; });

test("shows cards immediately while poster requests remain unresolved and preserves navigation/date display", async () => {
  AxiosApi.moviesByGenre.mockResolvedValue(page(films(2)));
  AxiosApi.moviePosterStatuses.mockImplementation(() => new Promise(() => {}));
  render(<Search />); await start();
  expect(screen.getByRole("button", { name: "영화 1 상세 페이지" })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "영화 2 상세 페이지" })).toBeInTheDocument();
  expect(screen.getAllByText("2024.01.01")).toHaveLength(2);
  fireEvent.click(screen.getByRole("button", { name: "영화 1 상세 페이지" }));
  expect(mockNavigate).toHaveBeenCalledWith("/movie/20260001");
});

test("keeps SUCCESS PENDING PROCESSING FAILED and missing-poster movies visible", async () => {
  const items = films(5); AxiosApi.moviesByGenre.mockResolvedValue(page(items));
  AxiosApi.moviePosterStatuses.mockResolvedValue({ data: items.slice(0, 4).map((m, i) => ({ movieCode: m.movieCode, status: ["SUCCESS", "PENDING", "PROCESSING", "FAILED"][i], posterUrl: i === 0 ? "/posters/ready.jpg" : "" })) });
  render(<Search />); await start();
  items.forEach(m => expect(screen.getByRole("button", { name: `${m.title} 상세 페이지` })).toBeInTheDocument());
  expect(screen.getByRole("img", { name: "영화 1 포스터" })).toHaveAttribute("src", expect.stringContaining("/posters/ready.jpg"));
  fireEvent.error(screen.getByRole("img", { name: "영화 1 포스터" }));
  expect(screen.getByRole("button", { name: "영화 1 상세 페이지" })).toBeInTheDocument();
});

test("stops poster polling with a delayed state rather than collection failure", async () => {
  const items = films(1); AxiosApi.moviesByGenre.mockResolvedValue(page(items));
  AxiosApi.moviePosterStatuses.mockResolvedValue({ data: [{ movieCode: items[0].movieCode, status: "PROCESSING", posterUrl: "" }] });
  render(<Search />); await start();
  for (const delay of [2500, 5000, 10000]) { await act(async () => { jest.advanceTimersByTime(delay); }); await flush(); }
  expect(AxiosApi.moviePosterStatuses).toHaveBeenCalledTimes(4);
  expect(screen.getByText("포스터 확인 지연")).toBeInTheDocument();
  expect(screen.queryByText("포스터 수집 실패")).not.toBeInTheDocument();
  await act(async () => { jest.advanceTimersByTime(60000); });
  expect(AxiosApi.moviePosterStatuses).toHaveBeenCalledTimes(4);
});

test("does not request an extra genre page when the last page has exactly ten movies", async () => {
  AxiosApi.moviesByGenre.mockResolvedValue(page(films(10), false));
  render(<Search />); await start(); await more();
  expect(screen.getAllByRole("button", { name: /상세 페이지$/ })).toHaveLength(10);
  expect(AxiosApi.moviesByGenre).toHaveBeenCalledTimes(1);
  expect(AxiosApi.moviesByGenre).toHaveBeenCalledWith("드라마", 1, expect.anything(), true);
  expect(screen.getByText("현재 DB에 등록된 해당 장르의 조회 결과를 모두 표시했습니다.")).toBeInTheDocument();
});

test("deduplicates within and across keyword pages and stops at the server last page", async () => {
  mockParams = new URLSearchParams("keyword=영화");
  AxiosApi.movieSearch.mockResolvedValueOnce(page([films(1)[0], films(1)[0]], true)).mockResolvedValueOnce(page([films(1)[0], films(2)[1]], false));
  render(<Search />); await start(); await more(); await more();
  expect(screen.getAllByRole("button", { name: /상세 페이지$/ })).toHaveLength(2);
  expect(AxiosApi.movieSearch).toHaveBeenCalledTimes(2);
});

test("ignores old genre responses after switching to keyword search", async () => {
  let resolveOld;
  AxiosApi.moviesByGenre.mockImplementation(() => new Promise(resolve => { resolveOld = resolve; }));
  const view = render(<Search />); await start();
  mockParams = new URLSearchParams("keyword=새검색");
  AxiosApi.movieSearch.mockResolvedValue(page([{ ...films(1)[0], title: "새검색 영화" }]));
  view.rerender(<Search />); await start();
  await act(async () => { resolveOld(page([{ ...films(1)[0], title: "이전 장르 영화" }])); });
  expect(screen.getByRole("button", { name: "새검색 영화 상세 페이지" })).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "이전 장르 영화 상세 페이지" })).not.toBeInTheDocument();
});

test("uses an existing poster immediately without waiting for another status request", async () => {
  AxiosApi.moviesByGenre.mockResolvedValue(page([{ ...films(1)[0], posterUrl: "/posters/existing.jpg" }]));
  render(<Search />); await start();
  expect(screen.getByRole("img", { name: "영화 1 포스터" })).toHaveAttribute("src", expect.stringContaining("/posters/existing.jpg"));
  expect(AxiosApi.moviePosterStatuses).not.toHaveBeenCalled();
});

test("rechecks a delayed cached poster on return without requesting the movie page again", async () => {
  sessionStorage.setItem("momo-search-v2-genre-드라마", JSON.stringify({ movies: films(1), posterStatuses: { "20260001": "timeout" }, posterUrls: {}, hasNext: false, nextPage: 2 }));
  AxiosApi.moviePosterStatuses.mockResolvedValue({ data: [{ movieCode: "20260001", status: "SUCCESS", posterUrl: "/posters/ready.jpg" }] });
  render(<Search />); await start();
  expect(AxiosApi.moviesByGenre).not.toHaveBeenCalled();
  expect(screen.getByRole("img", { name: "영화 1 포스터" })).toHaveAttribute("src", expect.stringContaining("/posters/ready.jpg"));
});

test("does not request the same next page again while it is in flight", async () => {
  mockParams = new URLSearchParams("keyword=영화"); let finish;
  AxiosApi.movieSearch.mockResolvedValueOnce(page(films(1), true)).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
  render(<Search />); await start(); await more(); await more();
  expect(AxiosApi.movieSearch).toHaveBeenCalledTimes(2);
  await act(async () => { finish(page(films(1, 1), false)); }); await flush(); await more();
  expect(AxiosApi.movieSearch).toHaveBeenCalledTimes(2);
  expect(screen.getAllByRole("button", { name: /상세 페이지$/ })).toHaveLength(2);
});
