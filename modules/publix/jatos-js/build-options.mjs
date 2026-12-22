import { readFile } from "node:fs/promises";

export const jatosVersion = (await readFile(new URL("../../../VERSION", import.meta.url), "utf8")).trim();
if (!jatosVersion) throw new Error("VERSION must not be empty");

export const commonOptions = {
    bundle: true,
    define: { JATOS_VERSION: JSON.stringify(jatosVersion) },
    format: "iife",
    platform: "browser",
    target: "es2020",
    charset: "utf8",
    legalComments: "inline",
    logLevel: "info"
};
