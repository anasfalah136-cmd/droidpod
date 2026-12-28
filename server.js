import express from "express";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const docsDir = path.join(__dirname, "docs");

const app = express();
app.disable("x-powered-by");

app.use(express.static(docsDir, { index: "index.html", extensions: ["html"] }));

app.use((req, res, next) => {
  if (req.method !== "GET" && req.method !== "HEAD") {
    return res.status(405).end();
  }
  if (path.extname(req.path)) {
    return res.status(404).type("text/plain").send("Not found");
  }
  res.sendFile(path.join(docsDir, "index.html"), (err) => {
    if (err) next(err);
  });
});

const port = Number.parseInt(process.env.PORT || "3000", 10);
const host = "0.0.0.0";

app.listen(port, host, () => {
  console.log(`DroidPod web app listening on http://${host}:${port}`);
});
