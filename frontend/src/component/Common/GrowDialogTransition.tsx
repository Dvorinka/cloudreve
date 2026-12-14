import { Grow } from "@mui/material";
import { TransitionProps } from "@mui/material/transitions";
import React, { forwardRef } from "react";

export const GrowDialogTransition = forwardRef(function Transition(
  props: TransitionProps & {
    children: React.ReactElement;
  },
  ref: React.Ref<unknown>,
) {
  return <Grow ref={ref} {...props} />;
});
