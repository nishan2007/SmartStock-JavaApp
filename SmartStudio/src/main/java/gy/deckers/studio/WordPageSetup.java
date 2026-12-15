package gy.deckers.studio;

import com.google.gson.JsonObject;
import java.awt.*;
import java.util.*;
import javax.swing.*;

/** Writer uses hundredths of a millimetre. Keep the document precision until the user changes a field. */
final class WordPageSetup {
    private static final String[] KEYS={"Width","Height","LeftMargin","RightMargin","TopMargin","BottomMargin"};
    private static final String[] LABELS={"Width","Height","Left margin","Right margin","Top margin","Bottom margin"};
    private static final int[][] SIZES={{21590,27940},{21590,35560},{21000,29700}};
    private WordPageSetup(){}
    static Map<String,Integer> image(Component owner,JsonObject info){
        String[] fields={"width","height","left","top","right","bottom"};
        String[] labels={"Width","Height","Crop left","Crop top","Crop right","Crop bottom"};
        JSpinner[] spinners=new JSpinner[fields.length];
        JPanel panel=new JPanel(new GridLayout(0,2,12,8));
        for(int i=0;i<fields.length;i++){
            panel.add(new JLabel(labels[i]+" (mm)"));
            spinners[i]=millimetres(Math.max(0,info.get(fields[i]).getAsInt()));
            panel.add(spinners[i]);
        }
        if(JOptionPane.showConfirmDialog(owner,panel,"Picture size and crop",JOptionPane.OK_CANCEL_OPTION)!=0)return null;
        Map<String,Integer> values=new LinkedHashMap<>();
        for(int i=0;i<fields.length;i++)values.put(fields[i],value(spinners[i]));
        return values;
    }
    private static JSpinner millimetres(int value){
        return new JSpinner(new SpinnerNumberModel(value/100.0,0,1200,0.5));
    }
    private static int value(JSpinner spinner){
        return (int)Math.round(((Number)spinner.getValue()).doubleValue()*100);
    }
    static Map<String,Integer> show(Component owner,JsonObject data){
        JPanel panel=new JPanel(new GridLayout(0,2,12,8));
        JComboBox<String> sizes=new JComboBox<>(new String[]{"Letter","Legal","A4","Custom"});
        int w=data.get("Width").getAsInt(),h=data.get("Height").getAsInt();
        sizes.setSelectedIndex(3);
        for(int i=0;i<SIZES.length;i++)if(Math.abs(SIZES[i][0]-Math.min(w,h))<3&&Math.abs(SIZES[i][1]-Math.max(w,h))<3)sizes.setSelectedIndex(i);
        panel.add(new JLabel("Paper"));panel.add(sizes);
        JComboBox<String> direction=new JComboBox<>(new String[]{"Portrait","Landscape"});
        direction.setSelectedIndex(w>h?1:0);
        panel.add(new JLabel("Orientation"));panel.add(direction);
        JSpinner[] fields=new JSpinner[KEYS.length];
        for(int i=0;i<fields.length;i++){
            fields[i]=millimetres(data.get(KEYS[i]).getAsInt());
            panel.add(new JLabel(LABELS[i]+" (mm)"));panel.add(fields[i]);
        }
        sizes.addActionListener(e->{
            int choice=sizes.getSelectedIndex(),d=direction.getSelectedIndex();
            if(choice<3){
                fields[0].setValue(SIZES[choice][d]/100.0);
                fields[1].setValue(SIZES[choice][1-d]/100.0);
            }
        });
        direction.addActionListener(e->{
            Object a=fields[0].getValue();fields[0].setValue(fields[1].getValue());fields[1].setValue(a);
        });
        JSpinner columns=new JSpinner(new SpinnerNumberModel(data.get("columns").getAsInt(),1,8,1));
        panel.add(new JLabel("Text columns"));panel.add(columns);
        if(JOptionPane.showConfirmDialog(owner,panel,"Page setup",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=0)return null;
        Map<String,Integer> result=new LinkedHashMap<>();
        for(int i=0;i<fields.length;i++)result.put(KEYS[i],value(fields[i]));
        result.put("columns",(int)columns.getValue());
        return result;
    }
    static Map<String,Integer> paragraph(Component owner){
        var before=millimetres(0);var after=millimetres(0);var indent=millimetres(0);var tab=millimetres(0);
        if(JOptionPane.showConfirmDialog(owner,new Object[]{"Space before (mm)",before,"Space after (mm)",after,
                "First line indent (mm)",indent,"Tab stop (mm, 0 keeps existing tabs)",tab},"Paragraph",JOptionPane.OK_CANCEL_OPTION)!=0)return null;
        return Map.of("before",value(before),"after",value(after),"indent",value(indent),"tab",value(tab));
    }
}
