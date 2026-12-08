package com.jbkloh.dvd.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jbkloh.dvd.dto.request.AgendamentoAdminRequestDTO;
import com.jbkloh.dvd.dto.request.AgendamentoRequestDTO;
import com.jbkloh.dvd.dto.response.DashboardResumoResponseDTO;
import com.jbkloh.dvd.dto.response.DataSuspensaItemResponseDTO;
import com.jbkloh.dvd.dto.response.DestinatarioCancelamentoDTO;
import com.jbkloh.dvd.dto.response.ItemRankingComTipoResponseDTO;
import com.jbkloh.dvd.dto.response.ResumoAgendamentosResponseDTO;
import com.jbkloh.dvd.enums.TipoItem;
import com.jbkloh.dvd.exception.AppException;
import com.jbkloh.dvd.model.AgendamentoEntity;
import com.jbkloh.dvd.model.ClienteEntity;
import com.jbkloh.dvd.model.DataSuspensaEntity;
import com.jbkloh.dvd.model.ServicoEntity;
import com.jbkloh.dvd.model.UsuarioEntity;
import com.jbkloh.dvd.repository.AgendamentoRepository;
import com.jbkloh.dvd.repository.DataSuspensaRepository;
import com.jbkloh.dvd.repository.UsuarioRepository;

/**
 * Testes de regra de negócio do agendamento: conflito de horário, duplicidade
 * no mesmo dia, resolução do período (data início/fim) e remoção. Usa
 * Mockito puro (sem contexto Spring) para não depender de banco de dados.
 */
@ExtendWith(MockitoExtension.class)
class AgendamentoServiceTest {

    @Mock
    private AgendamentoRepository agendamentoRepository;

    @Mock
    private UsuarioRepository usuarioRepository;

    @Mock
    private ClienteService clienteService;

    @Mock
    private ServicoPrestadoService servicoPrestadoService;

    @Mock
    private SseService sseEmiterManager;

    @Mock
    private EmailService emailService;

    @Mock
    private DataSuspensaRepository dataSuspensaRepository;

    @InjectMocks
    private AgendamentoService agendamentoService;

    private AgendamentoRequestDTO criarRequestValido() {
        return new AgendamentoRequestDTO(
            LocalDate.now().plusDays(1),
            LocalTime.of(10, 0),
            "Cliente Teste",
            "cliente@teste.com",
            "24999999999",
            List.of(1L)
        );
    }

    private ServicoEntity criarServico(Long id, Double preco) {
        ServicoEntity servico = new ServicoEntity();
        servico.setId(id);
        servico.setNome("Corte");
        servico.setPreco(preco);
        return servico;
    }

    private ServicoEntity criarProduto(Long id, Double preco) {
        ServicoEntity produto = new ServicoEntity();
        produto.setId(id);
        produto.setNome("Pomada");
        produto.setPreco(preco);
        produto.setTipo(TipoItem.PRODUTO);
        return produto;
    }

    @Test
    void criarAgendamento_deveLancarConflito_quandoHorarioJaReservado() {
        AgendamentoRequestDTO req = criarRequestValido();
        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.dataAgendamento(), req.horaAgendamento()))
            .thenReturn(true);

        assertThatThrownBy(() -> agendamentoService.criarAgendamento(req))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.CONFLICT);

        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void criarAgendamento_deveLancarBadRequest_quandoClienteJaTemAgendamentoNoMesmoDia() {
        AgendamentoRequestDTO req = criarRequestValido();
        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.dataAgendamento(), req.horaAgendamento()))
            .thenReturn(false);
        when(agendamentoRepository.existsDuplicidadePorEmailEDataEStatus(req.email(), req.dataAgendamento(), true))
            .thenReturn(true);

        assertThatThrownBy(() -> agendamentoService.criarAgendamento(req))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void criarAgendamento_deveSalvarComValorTotalSomado_quandoDadosValidos() {
        AgendamentoRequestDTO req = criarRequestValido();
        ClienteEntity cliente = new ClienteEntity(req.nome(), req.email(), req.telefone());
        ServicoEntity servico = criarServico(1L, 70.0);

        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.dataAgendamento(), req.horaAgendamento()))
            .thenReturn(false);
        when(agendamentoRepository.existsDuplicidadePorEmailEDataEStatus(req.email(), req.dataAgendamento(), true))
            .thenReturn(false);
        when(clienteService.buscarOuCriarCliente(req.nome(), req.email(), req.telefone()))
            .thenReturn(cliente);
        when(servicoPrestadoService.validarEObterServicoParaAgendamento(1L))
            .thenReturn(servico);
        // O service usa a entidade retornada pelo save() para montar o DTO do evento
        // SSE disparado após a criação, então o mock precisa devolver uma entidade
        // "salva" (com cliente e itens preenchidos), não apenas `any()`.
        when(agendamentoRepository.save(any())).thenAnswer(invocation -> {
            AgendamentoEntity entidade = invocation.getArgument(0);
            entidade.setAgendamentoId(1L);
            return entidade;
        });

        var response = agendamentoService.criarAgendamento(req);

        assertThat(response.dataAgendamento()).isEqualTo(req.dataAgendamento());
        assertThat(response.horaAgendamento()).isEqualTo(req.horaAgendamento());
        verify(agendamentoRepository, times(1)).save(any());
    }

    @Test
    void criarAgendamentoAdmin_deveLancarConflito_quandoHorarioJaReservado() {
        AgendamentoAdminRequestDTO req = new AgendamentoAdminRequestDTO(
            "Cliente", "cliente@teste.com", null, LocalDate.now().plusDays(1), LocalTime.of(10, 0), List.of(1L, 2L));
        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.data(), req.horario()))
            .thenReturn(true);

        assertThatThrownBy(() -> agendamentoService.criarAgendamentoAdmin(req))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.CONFLICT);

        verify(clienteService, never()).buscarOuCriarClientePorEmail(any(), any(), any());
        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void criarAgendamentoAdmin_deveAssociarClienteResolvidoPorEmail() {
        AgendamentoAdminRequestDTO req = new AgendamentoAdminRequestDTO(
            "Cliente", "cliente@teste.com", null, LocalDate.now().plusDays(1), LocalTime.of(10, 0), List.of(1L, 2L));
        ClienteEntity cliente = new ClienteEntity("CLIENTE", req.email(), null);

        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.data(), req.horario()))
            .thenReturn(false);
        when(servicoPrestadoService.validarEObterItensParaAgendamento(List.of(1L, 2L)))
            .thenReturn(List.of(criarServico(1L, 50.0), criarProduto(2L, 30.0)));
        when(clienteService.buscarOuCriarClientePorEmail(req.nome(), req.email(), null)).thenReturn(cliente);
        when(agendamentoRepository.save(any())).thenAnswer(invocation -> {
            AgendamentoEntity entidade = invocation.getArgument(0);
            entidade.setAgendamentoId(10L);
            return entidade;
        });

        var response = agendamentoService.criarAgendamentoAdmin(req);

        assertThat(response.agendamentoId()).isEqualTo(10L);
        assertThat(response.clienteEmail()).isEqualTo("cliente@teste.com");
        assertThat(response.clienteTelefone()).isNull();
        assertThat(response.dataAgendamento()).isEqualTo(req.data());
        assertThat(response.horaAgendamento()).isEqualTo(req.horario());
        assertThat(response.valorTotal()).isEqualTo(80.0);
        assertThat(response.itens()).containsExactly("Corte", "Pomada");
    }

    @Test
    void criarAgendamentoAdmin_deveLancarBadRequest_quandoItemInexistente() {
        AgendamentoAdminRequestDTO req = new AgendamentoAdminRequestDTO(
            "Cliente", "cliente@teste.com", null, LocalDate.now().plusDays(1), LocalTime.of(10, 0), List.of(1L, 999L));

        when(agendamentoRepository.existsByDataAgendamentoAndHoraAgendamentoAndStatusAgendamentoTrue(req.data(), req.horario()))
            .thenReturn(false);
        when(servicoPrestadoService.validarEObterItensParaAgendamento(List.of(1L, 999L)))
            .thenThrow(new AppException("Os seguintes itens não estão disponíveis para agendamento: [999]", HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> agendamentoService.criarAgendamentoAdmin(req))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(clienteService, never()).buscarOuCriarClientePorEmail(any(), any(), any());
        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void deletarAgendamento_deveLancarNotFound_quandoIdNaoExiste() {
        when(agendamentoRepository.existsById(99L)).thenReturn(false);

        assertThatThrownBy(() -> agendamentoService.deletarAgendamento(99L))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.NOT_FOUND);

        verify(agendamentoRepository, never()).deleteById(anyLong());
    }

    @Test
    void deletarAgendamento_deveRemover_quandoIdExiste() {
        when(agendamentoRepository.existsById(1L)).thenReturn(true);

        agendamentoService.deletarAgendamento(1L);

        verify(agendamentoRepository, times(1)).deleteById(1L);
    }

    @Test
    void retornarDashboardResumo_deveUsarPrimeiroDiaDoMesAteHoje_quandoParametrosNulos() {
        LocalDate hoje = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
        LocalDate primeiroDiaDoMes = hoje.withDayOfMonth(1);

        when(agendamentoRepository.buscarResumoAgendamentosDoPeriodo(primeiroDiaDoMes, hoje))
            .thenReturn(new ResumoAgendamentosResponseDTO(3L, 150.0));
        when(agendamentoRepository.buscarRankingItensDoPeriodo(primeiroDiaDoMes, hoje))
            .thenReturn(List.of());

        DashboardResumoResponseDTO resultado = agendamentoService.retornarDashboardResumo(null, null, null);

        assertThat(resultado.dataInicio()).isEqualTo(primeiroDiaDoMes);
        assertThat(resultado.dataFim()).isEqualTo(hoje);
        assertThat(resultado.agendamentosCount()).isEqualTo(3L);
        assertThat(resultado.faturamento()).isEqualTo(150.0);
        verify(agendamentoRepository).buscarResumoAgendamentosDoPeriodo(primeiroDiaDoMes, hoje);
    }

    @Test
    void retornarDashboardResumo_deveUsarPeriodoInformado_quandoFornecido() {
        LocalDate inicio = LocalDate.of(2024, 3, 1);
        LocalDate fim = LocalDate.of(2024, 3, 31);

        when(agendamentoRepository.buscarResumoAgendamentosDoPeriodo(inicio, fim))
            .thenReturn(new ResumoAgendamentosResponseDTO(7L, 500.0));
        when(agendamentoRepository.buscarRankingItensDoPeriodo(inicio, fim))
            .thenReturn(List.of());

        DashboardResumoResponseDTO resultado = agendamentoService.retornarDashboardResumo(inicio, fim, null);

        assertThat(resultado.agendamentosCount()).isEqualTo(7L);
        assertThat(resultado.faturamento()).isEqualTo(500.0);
        verify(agendamentoRepository).buscarResumoAgendamentosDoPeriodo(inicio, fim);
    }

    @Test
    void retornarDashboardResumo_deveLancarBadRequest_quandoDataInicioAposDataFim() {
        LocalDate inicio = LocalDate.of(2024, 3, 31);
        LocalDate fim = LocalDate.of(2024, 3, 1);

        assertThatThrownBy(() -> agendamentoService.retornarDashboardResumo(inicio, fim, null))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void retornarDashboardResumo_deveMontarRankingsSeparadosPorTipoRespeitandoLimite() {
        LocalDate inicio = LocalDate.of(2024, 3, 1);
        LocalDate fim = LocalDate.of(2024, 3, 31);

        when(agendamentoRepository.buscarResumoAgendamentosDoPeriodo(inicio, fim))
            .thenReturn(new ResumoAgendamentosResponseDTO(0L, 0.0));
        when(agendamentoRepository.buscarRankingItensDoPeriodo(inicio, fim))
            .thenReturn(List.of(
                new ItemRankingComTipoResponseDTO(TipoItem.SERVICO, "Corte", 5L),
                new ItemRankingComTipoResponseDTO(TipoItem.SERVICO, "Barba", 2L),
                new ItemRankingComTipoResponseDTO(TipoItem.PRODUTO, "Shampoo", 4L)
            ));

        DashboardResumoResponseDTO resultado = agendamentoService.retornarDashboardResumo(inicio, fim, 1);

        assertThat(resultado.topServicos()).hasSize(1);
        assertThat(resultado.topServicos().get(0).nome()).isEqualTo("Corte");
        assertThat(resultado.servicoMaisSolicitado()).isEqualTo("Corte");
        assertThat(resultado.topProdutos()).hasSize(1);
        assertThat(resultado.topProdutos().get(0).nome()).isEqualTo("Shampoo");
        assertThat(resultado.produtoMaisSolicitado()).isEqualTo("Shampoo");
    }

    private static final String EMAIL_USUARIO = "cliente@teste.com";

    private AgendamentoEntity criarAgendamentoDoCliente(Long id, String emailCliente, boolean ativo) {
        AgendamentoEntity agendamento = new AgendamentoEntity();
        agendamento.setAgendamentoId(id);
        agendamento.setCliente(new ClienteEntity("CLIENTE", emailCliente, null));
        agendamento.setDataAgendamento(LocalDate.now().plusDays(1));
        agendamento.setHoraAgendamento(LocalTime.of(10, 0));
        agendamento.setValorTotal(50.0);
        agendamento.setItens(new java.util.ArrayList<>(List.of(criarServico(1L, 50.0))));
        agendamento.setStatusAgendamento(ativo);
        return agendamento;
    }

    private void usuarioExiste() {
        when(usuarioRepository.findByEmail(EMAIL_USUARIO)).thenReturn(Optional.of(new UsuarioEntity(EMAIL_USUARIO, Set.of())));
    }

    @Test
    void retornarTodosAgendamentosAtivosDoUsuario_deveConverterAgendamentosDoEmail() {
        usuarioExiste();
        when(agendamentoRepository.buscarAgendamentosAtivosPorEmail(EMAIL_USUARIO))
            .thenReturn(List.of(criarAgendamentoDoCliente(5L, EMAIL_USUARIO, true)));

        var response = agendamentoService.retornarTodosAgendamentosAtivosDoUsuario(EMAIL_USUARIO);

        assertThat(response).hasSize(1);
        assertThat(response.get(0).idAgendamento()).isEqualTo(5L);
        assertThat(response.get(0).statusAgendamento()).isTrue();
        assertThat(response.get(0).servicosProdutos()).extracting("nome").containsExactly("Corte");
    }

    @Test
    void retornarTodosAgendamentosAtivosDoUsuario_deveLancarNotFound_quandoUsuarioNaoExiste() {
        when(usuarioRepository.findByEmail(EMAIL_USUARIO)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> agendamentoService.retornarTodosAgendamentosAtivosDoUsuario(EMAIL_USUARIO))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void cancelarAgendamento_deveApenasDesativar_semExcluir() {
        usuarioExiste();
        AgendamentoEntity agendamento = criarAgendamentoDoCliente(5L, EMAIL_USUARIO, true);
        when(agendamentoRepository.findById(5L)).thenReturn(Optional.of(agendamento));
        when(agendamentoRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        var response = agendamentoService.cancelarAgendamento(5L, EMAIL_USUARIO);

        assertThat(response.statusAgendamento()).isFalse();
        assertThat(agendamento.getStatusAgendamento()).isFalse();
        verify(agendamentoRepository, never()).deleteById(anyLong());
        verify(agendamentoRepository, never()).delete(any());
        verify(sseEmiterManager).notificarCancelamentoAgendamento(
            argThat(dto -> dto.agendamentoId().equals(5L) && Boolean.FALSE.equals(dto.statusAgendamento())));
    }

    @Test
    void cancelarAgendamento_deveLancarNotFound_quandoAgendamentoNaoExiste() {
        usuarioExiste();
        when(agendamentoRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> agendamentoService.cancelarAgendamento(99L, EMAIL_USUARIO))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void cancelarAgendamento_naoDeveCancelarAgendamentoDeOutroUsuario() {
        usuarioExiste();
        AgendamentoEntity deOutro = criarAgendamentoDoCliente(6L, "outro@teste.com", true);
        when(agendamentoRepository.findById(6L)).thenReturn(Optional.of(deOutro));

        assertThatThrownBy(() -> agendamentoService.cancelarAgendamento(6L, EMAIL_USUARIO))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(deOutro.getStatusAgendamento()).isTrue();
        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void cancelarAgendamento_deveLancarConflito_quandoJaCancelado() {
        usuarioExiste();
        when(agendamentoRepository.findById(5L)).thenReturn(Optional.of(criarAgendamentoDoCliente(5L, EMAIL_USUARIO, false)));

        assertThatThrownBy(() -> agendamentoService.cancelarAgendamento(5L, EMAIL_USUARIO))
            .isInstanceOf(AppException.class)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.CONFLICT);

        verify(agendamentoRepository, never()).save(any());
        verify(sseEmiterManager, never()).notificarCancelamentoAgendamento(any());
    }

    // ---------------------------------------------------------------------
    // Suspensão de datas
    // ---------------------------------------------------------------------

    private static final LocalDate DATA_SUSPENSA = LocalDate.now().plusDays(1);

    private void assertConflito(org.assertj.core.api.ThrowableAssert.ThrowingCallable chamada, String mensagem) {
        assertThatThrownBy(chamada)
            .isInstanceOf(AppException.class)
            .hasMessage(mensagem)
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void listarHorariosOcupados_deveLancarConflito_quandoDataSuspensa() {
        when(dataSuspensaRepository.existsByDataSuspensa(DATA_SUSPENSA)).thenReturn(true);

        assertConflito(() -> agendamentoService.listarHorariosOcupados(DATA_SUSPENSA),
            "Esta data não está disponível para agendamento.");

        verify(agendamentoRepository, never()).findHorariosOcupadosPorData(any());
    }

    @Test
    void listarHorariosOcupados_deveRetornarHorarios_quandoDataNaoSuspensa() {
        when(agendamentoRepository.findHorariosOcupadosPorData(DATA_SUSPENSA)).thenReturn(List.of(LocalTime.of(9, 30)));

        assertThat(agendamentoService.listarHorariosOcupados(DATA_SUSPENSA)).containsExactly("09:30");
    }

    @Test
    void criarAgendamento_deveLancarConflito_quandoDataSuspensa() {
        AgendamentoRequestDTO req = criarRequestValido();
        when(dataSuspensaRepository.existsByDataSuspensa(req.dataAgendamento())).thenReturn(true);

        assertConflito(() -> agendamentoService.criarAgendamento(req),
            "Esta data não está disponível para agendamento.");

        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void criarAgendamentoAdmin_deveLancarConflito_quandoDataSuspensa() {
        AgendamentoAdminRequestDTO req = new AgendamentoAdminRequestDTO(
            "Cliente", "cliente@teste.com", null, DATA_SUSPENSA, LocalTime.of(10, 0), List.of(1L));
        when(dataSuspensaRepository.existsByDataSuspensa(DATA_SUSPENSA)).thenReturn(true);

        assertConflito(() -> agendamentoService.criarAgendamentoAdmin(req),
            "Esta data não está disponível para agendamento.");

        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void suspenderData_deveLancarConflito_quandoDataJaSuspensa() {
        when(dataSuspensaRepository.existsByDataSuspensa(DATA_SUSPENSA)).thenReturn(true);

        assertConflito(() -> agendamentoService.suspenderData(DATA_SUSPENSA), "Esta data já está suspensa.");

        verify(dataSuspensaRepository, never()).saveAndFlush(any());
        verify(agendamentoRepository, never()).save(any());
        verify(emailService, never()).enfileirarEmailsCancelamentoPorSuspensao(any(), any());
    }

    @Test
    void suspenderData_deveLancarConflito_quandoRestricaoUniqueViolada() {
        // Outra requisição suspendeu a mesma data entre a verificação e o insert.
        when(dataSuspensaRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("unique"));

        assertConflito(() -> agendamentoService.suspenderData(DATA_SUSPENSA), "Esta data já está suspensa.");

        verify(agendamentoRepository, never()).save(any());
        verify(emailService, never()).enfileirarEmailsCancelamentoPorSuspensao(any(), any());
    }

    @Test
    void suspenderData_semAgendamentos_deveRegistrarDataSemEnviarEmail() {
        when(agendamentoRepository.buscarDestinatariosComAgendamentoAtivoNaData(DATA_SUSPENSA)).thenReturn(List.of());
        when(agendamentoRepository.findByDataAgendamentoAndStatusAgendamentoTrueOrderByHoraAgendamentoAsc(DATA_SUSPENSA))
            .thenReturn(List.of());

        var response = agendamentoService.suspenderData(DATA_SUSPENSA);

        assertThat(response.dataSuspensa()).isEqualTo(DATA_SUSPENSA);
        assertThat(response.agendamentosCancelados()).isZero();
        verify(dataSuspensaRepository).saveAndFlush(argThat((DataSuspensaEntity d) -> DATA_SUSPENSA.equals(d.getDataSuspensa())));
        verify(emailService, never()).enfileirarEmailsCancelamentoPorSuspensao(any(), any());
    }

    @Test
    void suspenderData_comAgendamentos_deveCancelarSemExcluirEEnfileirarEmails() {
        AgendamentoEntity a1 = criarAgendamentoDoCliente(10L, "a@teste.com", true);
        AgendamentoEntity a2 = criarAgendamentoDoCliente(11L, "b@teste.com", true);
        prepararSuspensaoComAgendamentos(a1, a2);

        var response = agendamentoService.suspenderData(DATA_SUSPENSA);

        assertThat(response.agendamentosCancelados()).isEqualTo(2);
        assertThat(a1.getStatusAgendamento()).isFalse();
        assertThat(a2.getStatusAgendamento()).isFalse();
        verify(agendamentoRepository, never()).deleteById(anyLong());
        verify(sseEmiterManager, times(2)).notificarCancelamentoAgendamento(any());
        verify(emailService).enfileirarEmailsCancelamentoPorSuspensao(List.of(
            new DestinatarioCancelamentoDTO("a@teste.com", "CLIENTE"),
            new DestinatarioCancelamentoDTO("b@teste.com", "CLIENTE")), DATA_SUSPENSA);
    }

    @Test
    void suspenderData_deveEnfileirarEmailsSomenteAposCommit() {
        AgendamentoEntity a1 = criarAgendamentoDoCliente(10L, "a@teste.com", true);
        prepararSuspensaoComAgendamentos(a1);

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            agendamentoService.suspenderData(DATA_SUSPENSA);

            // Dentro da transação: nada foi enviado ainda.
            verify(emailService, never()).enfileirarEmailsCancelamentoPorSuspensao(any(), any());

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            verify(emailService).enfileirarEmailsCancelamentoPorSuspensao(
                List.of(new DestinatarioCancelamentoDTO("a@teste.com", "CLIENTE")), DATA_SUSPENSA);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void suspenderData_naoDeveEnviarEmails_quandoTransacaoFalha() {
        AgendamentoEntity a1 = criarAgendamentoDoCliente(10L, "a@teste.com", true);
        when(agendamentoRepository.buscarDestinatariosComAgendamentoAtivoNaData(DATA_SUSPENSA))
            .thenReturn(List.of(new DestinatarioCancelamentoDTO("a@teste.com", "CLIENTE")));
        when(agendamentoRepository.findByDataAgendamentoAndStatusAgendamentoTrueOrderByHoraAgendamentoAsc(DATA_SUSPENSA))
            .thenReturn(List.of(a1));
        when(agendamentoRepository.findById(10L)).thenReturn(Optional.of(a1));
        when(agendamentoRepository.save(any())).thenThrow(new RuntimeException("falha no banco"));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> agendamentoService.suspenderData(DATA_SUSPENSA))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("falha no banco");

            // No rollback o Spring chama afterCompletion, nunca afterCommit.
            TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

            verify(emailService, never()).enfileirarEmailsCancelamentoPorSuspensao(any(), any());
            verify(sseEmiterManager, never()).notificarCancelamentoAgendamento(any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void atualizarAgendamento_deveLancarConflito_quandoMantemAtivoEmDataSuspensa() {
        AgendamentoEntity existente = criarAgendamentoDoCliente(10L, "a@teste.com", true);
        when(agendamentoRepository.findById(10L)).thenReturn(Optional.of(existente));
        when(dataSuspensaRepository.existsByDataSuspensa(DATA_SUSPENSA)).thenReturn(true);

        var req = new com.jbkloh.dvd.dto.request.AgendamentoUpdateRequestDTO(
            10L, DATA_SUSPENSA, LocalTime.of(11, 0), true, List.of(1L));

        assertConflito(() -> agendamentoService.atualizarAgendamento(req),
            "Esta data não está disponível para agendamento.");

        verify(agendamentoRepository, never()).save(any());
    }

    private void prepararSuspensaoComAgendamentos(AgendamentoEntity... agendamentos) {
        List<DestinatarioCancelamentoDTO> destinatarios = java.util.Arrays.stream(agendamentos)
            .map(a -> new DestinatarioCancelamentoDTO(a.getCliente().getEmail(), a.getCliente().getNome()))
            .toList();
        when(agendamentoRepository.buscarDestinatariosComAgendamentoAtivoNaData(DATA_SUSPENSA)).thenReturn(destinatarios);
        when(agendamentoRepository.findByDataAgendamentoAndStatusAgendamentoTrueOrderByHoraAgendamentoAsc(DATA_SUSPENSA))
            .thenReturn(List.of(agendamentos));
        for (AgendamentoEntity a : agendamentos) {
            when(agendamentoRepository.findById(a.getAgendamentoId())).thenReturn(Optional.of(a));
        }
        when(agendamentoRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    // ---------------------------------------------------------------------
    // Listagem e reativação de datas suspensas
    // ---------------------------------------------------------------------

    @Test
    void listarDatasSuspensasAtuais_deveConsultarAPartirDeHojeEmSaoPaulo() {
        LocalDate hoje = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
        when(dataSuspensaRepository.findByDataSuspensaGreaterThanEqualOrderByDataSuspensaAsc(hoje))
            .thenReturn(List.of(new DataSuspensaEntity(hoje), new DataSuspensaEntity(hoje.plusDays(5))));

        List<DataSuspensaItemResponseDTO> datas = agendamentoService.listarDatasSuspensasAtuais();

        assertThat(datas).extracting(DataSuspensaItemResponseDTO::dataSuspensa)
            .containsExactly(hoje, hoje.plusDays(5));
    }

    @Test
    void reativarData_deveRemoverASuspensao() {
        when(dataSuspensaRepository.deleteByDataSuspensa(DATA_SUSPENSA)).thenReturn(1L);

        agendamentoService.reativarData(DATA_SUSPENSA);

        verify(dataSuspensaRepository).deleteByDataSuspensa(DATA_SUSPENSA);
        verify(agendamentoRepository, never()).save(any());
    }

    @Test
    void reativarData_deveLancarNotFound_quandoDataNaoEstaSuspensa() {
        when(dataSuspensaRepository.deleteByDataSuspensa(DATA_SUSPENSA)).thenReturn(0L);

        assertThatThrownBy(() -> agendamentoService.reativarData(DATA_SUSPENSA))
            .isInstanceOf(AppException.class)
            .hasMessage("Esta data não está suspensa.")
            .extracting(ex -> ((AppException) ex).getHttpStatus())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
