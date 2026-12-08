import { describe, expect, it, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import { TimeSelector } from "./time-selector"
import { timeSlots } from "@/lib/data"

describe("TimeSelector", () => {
  it("exibe a mensagem de dia suspenso no lugar da grade de horários", () => {
    render(<TimeSelector time={null} busyTimeSlots={[]} isLoading={false} isDiaSuspenso onSelect={vi.fn()} />)

    expect(screen.getByRole("status")).toHaveTextContent("Este dia está suspenso.")
    expect(screen.getByText(/Não é possível agendar nenhum horário na data selecionada/)).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: timeSlots[0] })).not.toBeInTheDocument()
  })

  it("exibe a grade normalmente quando o dia não está suspenso", () => {
    render(<TimeSelector time={null} busyTimeSlots={[]} isLoading={false} onSelect={vi.fn()} />)

    expect(screen.queryByText("Este dia está suspenso.")).not.toBeInTheDocument()
    expect(screen.getByRole("button", { name: timeSlots[0] })).toBeEnabled()
  })
})
