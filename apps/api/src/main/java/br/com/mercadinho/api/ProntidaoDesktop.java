package br.com.mercadinho.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class ProntidaoDesktop {
    @EventListener
    void publicarPorta(ApplicationReadyEvent evento) throws IOException {
        String arquivo = System.getenv("MERCADINHO_DESKTOP_READY_FILE");
        if (arquivo == null || arquivo.isBlank()) {
            return;
        }
        var contexto = (ServletWebServerApplicationContext) evento.getApplicationContext();
        Thread encerramento = new Thread(() -> {
            try {
                while (System.in.read() != -1) {
                    // O Electron mantém o pipe aberto enquanto o terminal estiver ativo.
                }
            } catch (IOException ignored) {
                // Um pipe interrompido também encerra a API local.
            }
            System.exit(0);
        }, "ciclo-api-desktop");
        encerramento.setDaemon(true);
        encerramento.start();
        Files.writeString(Path.of(arquivo), Integer.toString(contexto.getWebServer().getPort()),
                StandardOpenOption.CREATE_NEW);
    }
}
