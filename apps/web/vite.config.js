export default {
  server: {
    host: "127.0.0.1",
    strictPort: true,
    proxy: { "^/(v1/|oauth2/|login/|logout$)": { target: "http://127.0.0.1:8080", changeOrigin: false } }
  }
}
