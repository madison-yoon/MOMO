// 기존 YYYYMMDD / YYYY-MM-DD를 실제 달력 날짜로 검증한다.
export function normalizeReleaseDate(releaseDate) {
  const value = String(releaseDate ?? "").trim();
  const compact = /^\d{4}-\d{2}-\d{2}$/.test(value) ? value.replace(/-/g, "") : value;
  if (!/^\d{8}$/.test(compact)) return "";

  const year = Number(compact.slice(0, 4));
  const month = Number(compact.slice(4, 6));
  const day = Number(compact.slice(6, 8));
  const leapYear = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const daysInMonth = [31, leapYear ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  if (year < 1 || month < 1 || month > 12 || day < 1 || day > daysInMonth[month - 1]) return "";
  return compact;
}

// 화면의 기존 YYYY.MM.DD 표시와 누락/오류 문구를 유지한다.
export function formatReleaseDate(releaseDate) {
  if (!String(releaseDate ?? "").trim()) return "개봉일 정보 없음";
  const value = normalizeReleaseDate(releaseDate);
  if (!value) return "개봉일 확인 필요";
  return `${value.slice(0, 4)}.${value.slice(4, 6)}.${value.slice(6, 8)}`;
}
