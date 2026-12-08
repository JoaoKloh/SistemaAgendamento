import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { __resetApiClientParaTestes } from "@/lib/api-client"
import { filtrarDatasAPartirDe, reativarData, reativarDatas } from "./reativar-datas"
import { MENSAGEM_ERRO_GENERICO } from "./suspender-data"

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
  __resetApiClientParaTestes()
  fetchMock = vi.fn()
  vi.stubGlobal("fetch", fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

const itens = (...datas: string[]) => datas.map((dataSuspensa) => ({ dataSuspensa }))

describe("filtrarDatasAPartirDe", () => {
  it("exclui ontem, mantém hoje e datas futuras, em ordem e sem repetição", () => {
    const resultado = filtrarDatasAPartirDe(
      itens("2027-03-01", "2026-12-07", "2026-12-08", "2026-12-09", "2026-12-08", "lixo"),
      "2026-12-08"
    )
    expect(resultado).toEqual(["2026-12-08", "2026-12-09", "2027-03-01"])
  })
})

describe("reativarData", () => {
  it("envia DELETE ao BFF com a data no caminho", async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }))

    expect(await reativarData("2026-12-20")).toEqual({ data: "2026-12-20", status: "reativada" })
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toBe("/api/admin/datas-suspensas/2026-12-20")
    expect(init.method).toBe("DELETE")
    expect(init.credentials).toBe("include")
  })

  it.each([404, 409])("trata %s como data que já não estava suspensa", async (status) => {
    fetchMock.mockResolvedValue(new Response(JSON.stringify({ message: "x" }), { status }))

    expect(await reativarData("2026-12-20")).toEqual({ data: "2026-12-20", status: "nao-suspensa" })
  })

  it("não expõe detalhes técnicos em 5xx nem em falha de rede", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ message: "SQLState 23505" }), { status: 500 }))
    expect(await reativarData("2026-12-20")).toEqual({
      data: "2026-12-20",
      status: "erro",
      mensagem: MENSAGEM_ERRO_GENERICO,
    })

    fetchMock.mockRejectedValueOnce(new TypeError("fetch failed"))
    expect((await reativarData("2026-12-20")).status).toBe("erro")
  })

  it("informa falta de permissão em 403", async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 403 }))

    expect(await reativarData("2026-12-20")).toMatchObject({ status: "erro", mensagem: expect.stringMatching(/permissão/) })
  })
})

describe("reativarDatas", () => {
  it("processa uma data por vez, continua após falhas e separa os resultados", async () => {
    fetchMock.mockImplementation(async (url: string) => {
      if (url.endsWith("2026-12-20")) return new Response(null, { status: 204 })
      if (url.endsWith("2026-12-21")) return new Response(null, { status: 500 })
      return new Response(null, { status: 404 })
    })

    const resumo = await reativarDatas(["2026-12-20", "2026-12-21", "2026-12-22", "2026-12-20"])

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(resumo).toEqual({
      reativadas: ["2026-12-20"],
      naoSuspensas: ["2026-12-22"],
      falhas: [{ data: "2026-12-21", mensagem: MENSAGEM_ERRO_GENERICO }],
    })
  })
})
