import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { renderHook, waitFor } from "@testing-library/react"
import { SWRConfig } from "swr"
import type { ReactNode } from "react"
import { __resetApiClientParaTestes } from "@/lib/api-client"
import { useHorariosOcupados } from "./use-horarios-ocupados"

// Cache novo por teste para um resultado não vazar para o seguinte.
const wrapper = ({ children }: { children: ReactNode }) => (
  <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>
    {children}
  </SWRConfig>
)

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
  __resetApiClientParaTestes()
  fetchMock = vi.fn()
  vi.stubGlobal("fetch", fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("useHorariosOcupados", () => {
  it("devolve os horários ocupados de um dia disponível", async () => {
    fetchMock.mockResolvedValue(new Response(JSON.stringify(["09:00", "10:30"]), { status: 200 }))

    const { result } = renderHook(() => useHorariosOcupados("2026-12-20"), { wrapper })

    await waitFor(() => expect(result.current.isLoadingHorarios).toBe(false))
    expect(result.current.busyTimeSlots).toEqual(["09:00", "10:30"])
    expect(result.current.isDiaSuspenso).toBe(false)
    expect(fetchMock.mock.calls[0][0]).toBe("/api/agendamento/ocupados?data=2026-12-20")
  })

  it("marca o dia como suspenso quando o backend responde 409", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ message: "Esta data não está disponível para agendamento." }), { status: 409 })
    )

    const { result } = renderHook(() => useHorariosOcupados("2026-12-20"), { wrapper })

    await waitFor(() => expect(result.current.isDiaSuspenso).toBe(true))
    expect(result.current.busyTimeSlots).toEqual([])
  })

  it("não confunde outras falhas com dia suspenso", async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 500 }))

    const { result } = renderHook(() => useHorariosOcupados("2026-12-20"), { wrapper })

    await waitFor(() => expect(fetchMock).toHaveBeenCalled())
    await waitFor(() => expect(result.current.isLoadingHorarios).toBe(false))
    expect(result.current.isDiaSuspenso).toBe(false)
  })
})
