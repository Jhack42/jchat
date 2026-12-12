"use client";

import { ThemeProvider as NextThemesProvider, useTheme } from "next-themes";
import { Toaster } from "sileo";

export function Providers({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <NextThemesProvider
      attribute="class"
      defaultTheme="system"
      disableTransitionOnChange
      enableSystem
    >
      {children}
      <ThemeAwareToaster />
    </NextThemesProvider>
  );
}

function ThemeAwareToaster() {
  const { resolvedTheme } = useTheme();
  const sileoTheme = resolvedTheme === "light" ? "dark" : "light";

  return (
    <Toaster
      position="top-center"
      theme={sileoTheme}
    />
  );
}
