import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { __resetApiClientParaTestes, apiFetch, navegacao, REFRESH_PATH } from "./api-client"

type Rota = (init?: RequestInit) => Response | Promise<Response>

function resposta(status: number, corpo = "") {
  return new Response(status === 204 ? null : corpo, { status })
}

function deferred<T>() {
  let resolve!: (valor: T) => void
  const promise = new Promise<T>((r) => (resolve = r))
  return { promise, resolve }
}

let rotas: Record<string, Rota[]>
let fetchMock: ReturnType<typeof vi.fn>
let irPara: ReturnType<typeof vi.spyOn>

// Cada URL consome as respostas da sua fila em ordem; a última se repete.
function configurarRotas(definicao: Record<string, Rota[]>) {
  rotas = definicao
}

function chamadasPara(url: string) {
  return fetchMock.mock.calls.filter(([u]) => u === url)
}

beforeEach(() => {
  __resetApiClientParaTestes()
  fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    const fila = rotas[url]
    if (!fila) throw new Error(`rota não simulada: ${url}`)
    const rota = fila.length > 1 ? fila.shift()! : fila[0]
    return rota(init)
  })
  vi.stubGlobal("fetch", fetchMock)
  irPara = vi.spyOn(navegacao, "irPara").mockImplementation(() => {})
  window.history.replaceState({}, "", "/meus-agendamentos?aba=ativos")
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe("apiFetch", () => {
  it("requisição bem-sucedida não aciona renovação", async () => {
    configurarRotas({ "/api/servicos": [() => resposta(200, "[]")] })

    const res = await apiFetch("/api/servicos")

    expect(res.status).toBe(200)
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock.mock.calls[0][1]).toMatchObject({ credentials: "include" })
  })

  it("401 seguido de refresh bem-sucedido repete a requisição original uma vez", async () => {
    configurarRotas({
      "/api/usuario/agendamentos": [() => resposta(401), () => resposta(200, "[]")],
      [REFRESH_PATH]: [() => resposta(204)],
    })

    const res = await apiFetch("/api/usuario/agendamentos")

    expect(res.status).toBe(200)
    expect(fetchMock.mock.calls.map(([u]) => u)).toEqual([
      "/api/usuario/agendamentos",
      REFRESH_PATH,
      "/api/usuario/agendamentos",
    ])
    expect(chamadasPara(REFRESH_PATH)[0][1]).toMatchObject({ method: "POST", credentials: "include" })
  })

  it("a repetição reenvia método, corpo e cabeçalhos originais", async () => {
    configurarRotas({
      "/api/agendamento/criar": [() => resposta(401), () => resposta(201)],
      [REFRESH_PATH]: [() => resposta(204)],
    })
    const init = { method: "POST", headers: { "Content-Type": "application/json" }, body: '{"a":1}' }

    await apiFetch("/api/agendamento/criar", init)

    const [primeira, repeticao] = chamadasPara("/api/agendamento/criar")
    expect(repeticao[1]).toEqual(primeira[1])
    expect(repeticao[1]).toMatchObject(init)
  })

  it("401 na repetição não dispara nova renovação (sem loop)", async () => {
    configurarRotas({
      "/api/usuario/agendamentos": [() => resposta(401)],
      [REFRESH_PATH]: [() => resposta(204)],
    })

    const res = await apiFetch("/api/usuario/agendamentos")

    expect(res.status).toBe(401)
    expect(chamadasPara(REFRESH_PATH)).toHaveLength(1)
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })

  it("401 na própria chamada de refresh não tenta renovar de novo", async () => {
    configurarRotas({ [REFRESH_PATH]: [() => resposta(401)] })

    const res = await apiFetch(REFRESH_PATH, { method: "POST" })

    expect(res.status).toBe(401)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("401 nas rotas de login (OTP) não aciona renovação", async () => {
    configurarRotas({ "/api/login/verificarcodigo": [() => resposta(401)] })

    await apiFetch("/api/login/verificarcodigo", { method: "POST" })

    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("refresh expirado/inválido leva ao login preservando a página de origem", async () => {
    configurarRotas({
      "/api/usuario/agendamentos": [() => resposta(401)],
      [REFRESH_PATH]: [() => resposta(401)],
    })
    const cookieSetter = vi.spyOn(document, "cookie", "set")

    const res = await apiFetch("/api/usuario/agendamentos")

    expect(res.status).toBe(401)
    expect(chamadasPara("/api/usuario/agendamentos")).toHaveLength(1)
    expect(irPara).toHaveBeenCalledTimes(1)
    expect(irPara).toHaveBeenCalledWith("/auth/login?redirect=%2Fmeus-agendamentos%3Faba%3Dativos")
    expect(cookieSetter).toHaveBeenCalledWith(expect.stringMatching(/^is-authenticated=;.*Max-Age=0/))
  })

  it("sessão expirada em página pública não redireciona", async () => {
    window.history.replaceState({}, "", "/")
    configurarRotas({
      "/api/servicos": [() => resposta(401)],
      [REFRESH_PATH]: [() => resposta(401)],
    })

    const res = await apiFetch("/api/servicos")

    expect(res.status).toBe(401)
    expect(irPara).not.toHaveBeenCalled()
  })

  it("403 não chama o refresh nem encerra a sessão", async () => {
    configurarRotas({ "/api/admin/agendamentos": [() => resposta(403)] })
    const cookieSetter = vi.spyOn(document, "cookie", "set")

    const res = await apiFetch("/api/admin/agendamentos")

    expect(res.status).toBe(403)
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(chamadasPara(REFRESH_PATH)).toHaveLength(0)
    expect(irPara).not.toHaveBeenCalled()
    expect(cookieSetter).not.toHaveBeenCalled()
  })

  it("erro de rede é propagado sem tentativa de renovação", async () => {
    configurarRotas({
      "/api/servicos": [() => Promise.reject(new TypeError("Failed to fetch"))],
    })

    await expect(apiFetch("/api/servicos")).rejects.toThrow("Failed to fetch")
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("erro de validação (400) não aciona renovação", async () => {
    configurarRotas({ "/api/agendamento/criar": [() => resposta(400)] })

    const res = await apiFetch("/api/agendamento/criar", { method: "POST" })

    expect(res.status).toBe(400)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("401 simultâneos compartilham uma única renovação e todos são repetidos", async () => {
    const refresh = deferred<Response>()
    const tentativas: Record<string, number> = {}
    const protegida = (url: string): Rota[] => [
      () => {
        tentativas[url] = (tentativas[url] ?? 0) + 1
        return resposta(tentativas[url] === 1 ? 401 : 200, "ok")
      },
    ]
    configurarRotas({
      "/api/a": protegida("/api/a"),
      "/api/b": protegida("/api/b"),
      "/api/c": protegida("/api/c"),
      [REFRESH_PATH]: [() => refresh.promise],
    })

    const pendentes = Promise.all([apiFetch("/api/a"), apiFetch("/api/b"), apiFetch("/api/c")])
    await vi.waitFor(() => expect(chamadasPara(REFRESH_PATH)).toHaveLength(1))
    // Enquanto a renovação não termina, nenhuma requisição é repetida.
    expect(fetchMock).toHaveBeenCalledTimes(4)

    refresh.resolve(resposta(204))
    const respostas = await pendentes

    expect(respostas.map((r) => r.status)).toEqual([200, 200, 200])
    expect(chamadasPara(REFRESH_PATH)).toHaveLength(1)
    expect(fetchMock).toHaveBeenCalledTimes(7)
  })

  it("falha da renovação rejeita todas as pendentes com 401 e redireciona uma vez", async () => {
    const refresh = deferred<Response>()
    configurarRotas({
      "/api/a": [() => resposta(401)],
      "/api/b": [() => resposta(401)],
      [REFRESH_PATH]: [() => refresh.promise],
    })

    const pendentes = Promise.all([apiFetch("/api/a"), apiFetch("/api/b")])
    await vi.waitFor(() => expect(chamadasPara(REFRESH_PATH)).toHaveLength(1))
    refresh.resolve(resposta(401))
    const respostas = await pendentes

    expect(respostas.map((r) => r.status)).toEqual([401, 401])
    expect(chamadasPara("/api/a")).toHaveLength(1)
    expect(chamadasPara("/api/b")).toHaveLength(1)
    expect(chamadasPara(REFRESH_PATH)).toHaveLength(1)
    expect(irPara).toHaveBeenCalledTimes(1)
  })

  it("409 (outra aba já renovou) é tratado como sessão válida e repete a requisição", async () => {
    configurarRotas({
      "/api/usuario/agendamentos": [() => resposta(401), () => resposta(200)],
      [REFRESH_PATH]: [() => resposta(409)],
    })

    const res = await apiFetch("/api/usuario/agendamentos")

    expect(res.status).toBe(200)
    expect(irPara).not.toHaveBeenCalled()
  })

  it("falha transitória do refresh (429/5xx) não desloga", async () => {
    for (const status of [429, 500]) {
      __resetApiClientParaTestes()
      fetchMock.mockClear()
      configurarRotas({
        "/api/usuario/agendamentos": [() => resposta(401)],
        [REFRESH_PATH]: [() => resposta(status)],
      })
      const cookieSetter = vi.spyOn(document, "cookie", "set")

      const res = await apiFetch("/api/usuario/agendamentos")

      expect(res.status).toBe(401)
      expect(chamadasPara("/api/usuario/agendamentos")).toHaveLength(1)
      expect(irPara).not.toHaveBeenCalled()
      expect(cookieSetter).not.toHaveBeenCalled()
      cookieSetter.mockRestore()
    }
  })

  it("nova renovação é possível depois que a anterior terminou", async () => {
    configurarRotas({
      "/api/a": [() => resposta(401), () => resposta(200), () => resposta(401), () => resposta(200)],
      [REFRESH_PATH]: [() => resposta(204)],
    })

    await apiFetch("/api/a")
    await apiFetch("/api/a")

    expect(chamadasPara(REFRESH_PATH)).toHaveLength(2)
  })
})
