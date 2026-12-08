import useSWR from "swr"
import { apiFetch } from "@/lib/api-client"

interface DisponibilidadeDoDia {
  ocupados: string[]
  suspenso: boolean
}

// GET /agendamento/ocupados responde 409 quando a data foi suspensa pelo
// salão (validarDataNaoSuspensa no backend). Não é falha: o dia simplesmente
// não aceita nenhum horário, e a tela precisa dizer isso em vez de exibir a
// grade como se estivesse livre.
const fetcher = (url: string): Promise<DisponibilidadeDoDia> => apiFetch(url).then(async (res) => {
  if (res.status === 409) return { ocupados: [], suspenso: true }
  if (!res.ok) throw new Error("Não foi possível carregar os horários ocupados.")
  return { ocupados: (await res.json()) as string[], suspenso: false }
})

/**
 * Carrega os horários já reservados para a data informada (formato YYYY-MM-DD).
 * A chave do SWR já muda a cada dia selecionado, então o cache/deduplicação
 * substitui o controle manual de "já busquei essa data" feito antes com refs.
 */
export function useHorariosOcupados(dataFormatada: string | null) {
  const { data, isLoading } = useSWR<DisponibilidadeDoDia>(
    dataFormatada ? `/api/agendamento/ocupados?data=${dataFormatada}` : null,
    fetcher
  )

  return {
    busyTimeSlots: data?.ocupados ?? [],
    isLoadingHorarios: isLoading,
    isDiaSuspenso: data?.suspenso ?? false,
  }
}
