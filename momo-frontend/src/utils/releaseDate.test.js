import { formatReleaseDate } from "./releaseDate";

test.each(["20161207", "2016-12-07", " 2016-12-07 "])("formats legacy release date %s", (value) => {
  expect(formatReleaseDate(value)).toBe("2016.12.07");
});
test.each(["20240229", "2024-02-29"])("accepts leap day %s", (value) => {
  expect(formatReleaseDate(value)).toBe("2024.02.29");
});
test.each([null, undefined, "", " "])("handles missing date %s", (value) => {
  expect(formatReleaseDate(value)).toBe("개봉일 정보 없음");
});
test.each(["20230229", "2026-02-30", "20261301", "00000101", "2016/12/07", "unknown"])("rejects invalid date %s", (value) => {
  expect(formatReleaseDate(value)).toBe("개봉일 확인 필요");
});
