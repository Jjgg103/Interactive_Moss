package com.mycompany.interactive_moss;
import com.mycompany.interactive_moss.Python_Scripts.*;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.beans.PropertyVetoException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.swing.JButton;
import javax.swing.JDesktopPane;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JInternalFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

/**
 * Ventana principal: un escritorio con ventanas internas, como las de un sistema operativo.
 * Cada ventana de simulación estudia un material por su cuenta (una fase de la aleación) y
 * «Solapar espectros» abre una ventana de observación con todas las fases juntas.
 * Cada ventana tiene su propio intervalo de velocidades (eje X), también la de solapamiento.
 */
public class Interactive_Moss {
    private static final int DESPLAZAMIENTO_CASCADA = 30;

    private final JFrame ventana = new JFrame("Simulador de Espectroscopía Mössbauer");
    private final JDesktopPane escritorio = new JDesktopPane();
    private int contadorSimulaciones = 0;
    private int contadorSolapamientos = 0;
    private File carpetaCarga;   // la del último espectro cargado: el selector vuelve a abrirse ahí

    public static void main(String[] args) {
        // Al salir se cierran los motores que sigan abiertos (ventana Interactive, editor):
        // si no, se quedan bloqueando los archivos de la instalación y el instalador no termina
        Runtime.getRuntime().addShutdownHook(new Thread(
                () -> ProcessHandle.current().descendants().forEach(ProcessHandle::destroyForcibly),
                "cerrar-motores"));
        SwingUtilities.invokeLater(() -> new Interactive_Moss().mostrar());
    }

    private void mostrar() {
        escritorio.setBackground(new Color(96, 110, 128));

        JButton botonNueva = new JButton("Nueva simulación");
        botonNueva.setToolTipText("Abre otra ventana de simulación para estudiar otro material (otra fase de la aleación)");
        botonNueva.addActionListener(e -> nuevaSimulacion());

        JButton botonSolapar = new JButton("Solapar espectros");
        botonSolapar.setToolTipText("Abre una ventana de observación con el espectro de la aleación y el de cada fase");
        botonSolapar.addActionListener(e -> solapar());

        JButton botonCargar = new JButton("Cargar espectro");
        botonCargar.setToolTipText("Abre un espectro guardado en un archivo de texto (.txt, .dat, .csv...) y lo grafica");
        botonCargar.addActionListener(e -> cargarEspectro());

        JButton botonCascada = new JButton("Cascada");
        botonCascada.addActionListener(e -> cascada());
        JButton botonMosaico = new JButton("Mosaico");
        botonMosaico.addActionListener(e -> mosaico());

        JToolBar barra = new JToolBar();
        barra.setFloatable(false);
        barra.add(botonNueva);
        barra.add(botonSolapar);
        barra.add(botonCargar);
        barra.addSeparator();
        barra.add(botonCascada);
        barra.add(botonMosaico);

        ventana.setJMenuBar(crearMenu());
        ventana.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        ventana.add(barra, BorderLayout.NORTH);
        ventana.add(escritorio, BorderLayout.CENTER);
        // Ocupa el área útil de la pantalla (sin la barra de tareas): caben varias ventanas
        Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        ventana.setBounds(area);
        ventana.setVisible(true);
        // La primera ventana de simulación, cuando el escritorio ya tiene su tamaño
        SwingUtilities.invokeLater(this::nuevaSimulacion);
    }

    private JMenuBar crearMenu() {
        JMenu menu = new JMenu("Ventanas");
        menu.setMnemonic(KeyEvent.VK_V);
        // La lista de ventanas abiertas se rehace cada vez que se abre el menú
        menu.addMenuListener(new MenuListener() {
            @Override public void menuSelected(MenuEvent e) { rellenarMenu(menu); }
            @Override public void menuDeselected(MenuEvent e) {}
            @Override public void menuCanceled(MenuEvent e) {}
        });
        rellenarMenu(menu);
        JMenuBar barra = new JMenuBar();
        barra.add(menu);
        return barra;
    }

    private void rellenarMenu(JMenu menu) {
        menu.removeAll();
        JMenuItem nueva = new JMenuItem("Nueva simulación");
        nueva.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_N, InputEvent.CTRL_DOWN_MASK));
        nueva.addActionListener(e -> nuevaSimulacion());
        JMenuItem solapar = new JMenuItem("Solapar espectros");
        solapar.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_L, InputEvent.CTRL_DOWN_MASK));
        solapar.addActionListener(e -> solapar());
        JMenuItem cargar = new JMenuItem("Cargar espectro...");
        cargar.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK));
        cargar.addActionListener(e -> cargarEspectro());
        JMenuItem cascada = new JMenuItem("Cascada");
        cascada.addActionListener(e -> cascada());
        JMenuItem mosaico = new JMenuItem("Mosaico");
        mosaico.addActionListener(e -> mosaico());
        menu.add(nueva);
        menu.add(solapar);
        menu.add(cargar);
        menu.addSeparator();
        menu.add(cascada);
        menu.add(mosaico);

        JInternalFrame[] abiertas = escritorio.getAllFrames();
        if (abiertas.length > 0) {
            menu.addSeparator();
            for (JInternalFrame f : abiertas) {
                JMenuItem item = new JMenuItem(f.getTitle(), f.getFrameIcon());
                item.addActionListener(e -> activar(f));
                menu.add(item);
            }
        }
    }

    private void nuevaSimulacion() {
        VentanaSimulacion v = new VentanaSimulacion(++contadorSimulaciones);
        // La primera ocupa todo el escritorio; las siguientes, en cascada sobre la última
        if (escritorio.getAllFrames().length == 0) {
            agregar(v, 0, 0, escritorio.getWidth(), escritorio.getHeight());
        } else {
            int n = escritorio.getAllFrames().length % 8;
            agregar(v, n * DESPLAZAMIENTO_CASCADA, n * DESPLAZAMIENTO_CASCADA,
                    (int) (escritorio.getWidth() * 0.85), (int) (escritorio.getHeight() * 0.85));
        }
    }

    // Fases: el último espectro generado en cada ventana de simulación abierta
    private void solapar() {
        List<ParametrosFase> fases = new ArrayList<>();
        List<String> sinEspectro = new ArrayList<>();
        for (VentanaSimulacion v : simulaciones()) {
            if (v.getUltimaFase() != null) fases.add(v.getUltimaFase());
            else sinEspectro.add("#" + v.getNumero());
        }
        if (fases.size() < 2) {
            JOptionPane.showMessageDialog(ventana,
                "Para solapar hacen falta al menos dos ventanas de simulación con su espectro generado.\n"
                + "Abra otra con «Nueva simulación» y pulse «Generar espectro» en cada una.",
                "Solapar espectros", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // Una sola muestra en un solo experimento: Nexus solo admite un isótopo resonante
        Set<String> isotopos = new TreeSet<>();
        for (ParametrosFase f : fases) isotopos.add(f.isotopo());
        if (isotopos.size() > 1) {
            JOptionPane.showMessageDialog(ventana,
                "Las fases usan isótopos distintos (" + String.join(", ", isotopos) + ").\n"
                + "El espectro de una aleación se mide con un solo isótopo resonante: genere todas con el mismo.",
                "Solapar espectros", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!sinEspectro.isEmpty()) {
            System.out.println("Solapamiento sin las ventanas sin espectro: " + String.join(", ", sinEspectro));
        }
        VentanaSolapamiento s = new VentanaSolapamiento(++contadorSolapamientos, fases);
        int w = (int) (escritorio.getWidth() * 0.9), h = (int) (escritorio.getHeight() * 0.9);
        agregar(s, (escritorio.getWidth() - w) / 2, (escritorio.getHeight() - h) / 2, w, h);
    }

    // Un espectro de un archivo de texto, en su propia ventana (por ahora solo se grafica)
    private void cargarEspectro() {
        JFileChooser selector = new JFileChooser(carpetaCarga);
        selector.setDialogTitle("Cargar espectro");
        selector.setFileFilter(VentanaEspectroCargado.filtroEspectros());
        if (selector.showOpenDialog(ventana) != JFileChooser.APPROVE_OPTION) return;
        File archivo = selector.getSelectedFile();
        carpetaCarga = archivo.getParentFile();
        try {
            VentanaEspectroCargado v = VentanaEspectroCargado.cargar(archivo);
            int w = (int) (escritorio.getWidth() * 0.7), h = (int) (escritorio.getHeight() * 0.6);
            agregar(v, (escritorio.getWidth() - w) / 2, (escritorio.getHeight() - h) / 2, w, h);
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(ventana,
                "No se pudo cargar «" + archivo.getName() + "»:\n" + ex.getMessage(),
                "Cargar espectro", JOptionPane.ERROR_MESSAGE);
        }
    }

    // Ventanas de simulación abiertas, por número
    private List<VentanaSimulacion> simulaciones() {
        List<VentanaSimulacion> lista = new ArrayList<>();
        for (JInternalFrame f : escritorio.getAllFrames()) {
            if (f instanceof VentanaSimulacion v) lista.add(v);
        }
        lista.sort(Comparator.comparingInt(VentanaSimulacion::getNumero));
        return lista;
    }

    private void agregar(JInternalFrame f, int x, int y, int w, int h) {
        f.setBounds(x, y, Math.max(w, 300), Math.max(h, 200));
        escritorio.add(f);
        f.setVisible(true);
        activar(f);
    }

    private static void activar(JInternalFrame f) {
        try {
            if (f.isIcon()) f.setIcon(false);
            f.setSelected(true);
        } catch (PropertyVetoException e) {
            // la ventana no quiso activarse: se deja como está
        }
        f.toFront();
    }

    // Ventanas que se pueden recolocar (no minimizadas), sin maximizar
    private List<JInternalFrame> recolocables() {
        List<JInternalFrame> lista = new ArrayList<>();
        for (JInternalFrame f : escritorio.getAllFrames()) {
            if (f.isIcon()) continue;
            try {
                f.setMaximum(false);
            } catch (PropertyVetoException e) {
                continue;
            }
            lista.add(0, f);   // getAllFrames da primero la de delante: se invierte el orden
        }
        return lista;
    }

    private void cascada() {
        List<JInternalFrame> lista = recolocables();
        int w = (int) (escritorio.getWidth() * 0.8), h = (int) (escritorio.getHeight() * 0.8);
        for (int i = 0; i < lista.size(); i++) {
            int d = (i % 8) * DESPLAZAMIENTO_CASCADA;
            lista.get(i).setBounds(d, d, w, h);
            lista.get(i).toFront();
        }
    }

    // Rejilla de columnas × filas lo más cuadrada posible
    private void mosaico() {
        List<JInternalFrame> lista = recolocables();
        if (lista.isEmpty()) return;
        int columnas = (int) Math.ceil(Math.sqrt(lista.size()));
        int filas = (int) Math.ceil(lista.size() / (double) columnas);
        int w = escritorio.getWidth() / columnas, h = escritorio.getHeight() / filas;
        for (int i = 0; i < lista.size(); i++) {
            lista.get(i).setBounds((i % columnas) * w, (i / columnas) * h, w, h);
        }
    }
}
