import axios from "axios";
import AxiosApi from "./AxiosApi";
jest.mock("axios", () => {
  const client = jest.fn();
  client.get = jest.fn().mockResolvedValue({ data: [] });
  client.post = jest.fn().mockResolvedValue({ data: [] });
  client.interceptors = { request: { use: jest.fn() }, response: { use: jest.fn() } };
  return client;
});
beforeEach(() => jest.clearAllMocks());
test("legacy genre clients keep the original parameters", async () => {
  await AxiosApi.moviesByGenre("드라마", 1, undefined);
  expect(axios.get).toHaveBeenCalledWith(expect.stringContaining("/api/movies/genre"), { params: { genre: "드라마", page: 1 }, signal: undefined });
});
test("search explicitly opts in to genre page metadata", async () => {
  await AxiosApi.moviesByGenre("드라마", 1, undefined, true);
  expect(axios.get).toHaveBeenCalledWith(expect.stringContaining("/api/movies/genre"), { params: { genre: "드라마", page: 1, includePageInfo: true }, signal: undefined });
});
test("only the caller requesting a poster timeout receives the additional option", async () => {
  await AxiosApi.moviePosterStatuses(["20260001"], undefined);
  expect(axios.post).toHaveBeenLastCalledWith(expect.stringContaining("/posters/status"), ["20260001"], { signal: undefined });
  await AxiosApi.moviePosterStatuses(["20260001"], undefined, 8000);
  expect(axios.post).toHaveBeenLastCalledWith(expect.stringContaining("/posters/status"), ["20260001"], { signal: undefined, timeout: 8000 });
});
