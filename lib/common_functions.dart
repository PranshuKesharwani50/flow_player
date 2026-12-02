import 'package:flutter/widgets.dart';

class CommonFunctions {

  static double height(BuildContext context, double size){
    return MediaQuery.of(context).size.height * size;
  }

  static double width(BuildContext context, double size){
    return MediaQuery.of(context).size.width * size;
  }
}