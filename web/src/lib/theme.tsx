import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from "react";

type Preference = "system" | "light" | "dark";
type Resolved = "light" | "dark";

type ThemeValue = {
  preference: Preference;
  resolved: Resolved;
  setPreference: (value: Preference) => void;
  toggle: () => void;
};

const ThemeContext = createContext<ThemeValue>({
  preference: "system",
  resolved: "light",
  setPreference: () => {},
  toggle: () => {},
});

function readPreference(): Preference {
  try {
    const saved = localStorage.getItem("provid-theme");
    if (saved === "light" || saved === "dark") return saved;
  } catch {
    // ignore
  }
  return "system";
}

function systemDark() {
  return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches;
}

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [preference, setPreferenceState] = useState<Preference>(readPreference);
  const [darkSystem, setDarkSystem] = useState<boolean>(systemDark);

  useEffect(() => {
    const media = window.matchMedia("(prefers-color-scheme: dark)");
    const onChange = (e: MediaQueryListEvent) => setDarkSystem(e.matches);
    media.addEventListener("change", onChange);
    return () => media.removeEventListener("change", onChange);
  }, []);

  const resolved: Resolved = preference === "system" ? (darkSystem ? "dark" : "light") : preference;

  useEffect(() => {
    document.documentElement.classList.toggle("dark", resolved === "dark");
    const meta = document.querySelector('meta[name="color-scheme"]');
    if (meta) meta.setAttribute("content", resolved === "dark" ? "dark" : "light");
  }, [resolved]);

  const value = useMemo<ThemeValue>(
    () => ({
      preference,
      resolved,
      setPreference: (next) => {
        setPreferenceState(next);
        try {
          localStorage.setItem("provid-theme", next);
        } catch {
          // ignore
        }
      },
      toggle: () => {
        const next: Preference = resolved === "dark" ? "light" : "dark";
        setPreferenceState(next);
        try {
          localStorage.setItem("provid-theme", next);
        } catch {
          // ignore
        }
      },
    }),
    [preference, resolved],
  );

  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>;
}

export function useTheme() {
  return useContext(ThemeContext);
}
